package tv.own.owntv.core.profile

import kotlinx.coroutines.flow.first
import tv.own.owntv.core.backup.UserDataResolver
import tv.own.owntv.core.customize.CustomizationStore
import tv.own.owntv.core.database.dao.ProfileDao
import tv.own.owntv.core.database.dao.SourceDao
import tv.own.owntv.core.database.entity.ProfileEntity
import tv.own.owntv.core.launcher.LauncherIntegrationRepository
import tv.own.owntv.core.settings.SettingsRepository
import tv.own.owntv.core.subtitles.OpenSubtitlesAccountManager
import tv.own.owntv.core.util.Pin

/**
 * Creating, editing, switching and deleting a profile — everything about a profile that is not
 * layout.
 *
 * Both apps run this. What a profile *is* spans more tables than the `profiles` row itself: its
 * sources, its OpenSubtitles login, its "start on this channel" target, and the app-wide active id
 * that every screen resolves its content against. Two independent implementations of that would
 * drift, and the two apps share one database.
 */
class ProfileManager(
    private val profileDao: ProfileDao,
    private val sourceDao: SourceDao,
    private val settings: SettingsRepository,
    private val launcherIntegration: LauncherIntegrationRepository,
    private val openSubtitlesAccounts: OpenSubtitlesAccountManager,
    private val avatars: ProfileAvatarStore,
    private val protection: ProfileProtection,
    private val customize: CustomizationStore,
    private val userData: UserDataResolver,
) {

    /** Make [id] the profile the app is showing. */
    suspend fun repairInheritedPlaylistLinks() = sourceDao.repairInheritedPlaylistLinks()

    suspend fun switchTo(id: Long) {
        repairInheritedPlaylistLinks()
        settings.setActiveProfile(id)
    }

    fun verifyPin(profile: ProfileEntity, pin: String): Boolean = Pin.verify(pin, profile.pinHash)

    /** Playlists already linked here, plus playlists that may be shared without a protected profile's PIN. */
    suspend fun playlistChoices(profileId: Long?): List<Pair<tv.own.owntv.core.database.entity.SourceEntity, Boolean>> {
        repairInheritedPlaylistLinks()
        val current = profileId?.let { sourceDao.sourceIdsForProfile(it).toSet() }.orEmpty()
        val assigned = sourceDao.allLinks().map { it.sourceId }.toSet()
        val allowed = current + (sourceDao.allSourceIds().toSet() - assigned)
        return sourceDao.getAllOnce().filter { it.id in allowed }.map { it to (it.id in current) }
    }

    /** Change links only: never delete a playlist, its catalog, or another profile's data. */
    suspend fun setPlaylists(profileId: Long, selected: Set<Long>) {
        require(profileDao.getById(profileId) != null)
        val allowed = playlistChoices(profileId).map { it.first.id }.toSet()
        require(selected.all { it in allowed })
        sourceDao.replaceProfileSources(profileId, selected)
        launcherIntegration.refreshProfile(profileId, allowBrowsableRequest = false)
    }

    /** New profiles start with only explicitly selected playlists. */
    suspend fun create(name: String, avatarId: Int, isKids: Boolean, pin: String?, fallbackName: String, sourceIds: Set<Long> = emptySet()): Long {
        val allowed = playlistChoices(null).map { it.first.id }.toSet()
        require(sourceIds.all { it in allowed })
        val id = profileDao.insert(
            ProfileEntity(
                name = name.ifBlank { fallbackName },
                avatarColor = 0,
                avatarId = avatarId,
                isKids = isKids,
                pinHash = pin?.takeIf { it.isNotBlank() }?.let { Pin.hash(it) },
            ),
        )
        sourceDao.replaceProfileSources(id, sourceIds)
        return id
    }

    /** Apply the editor's changes. [pin]: null keeps the existing PIN, "" removes it. */
    suspend fun edit(profile: ProfileEntity, name: String, avatarId: Int, isKids: Boolean, pin: String?) {
        val pinHash = when {
            pin == null -> profile.pinHash
            pin.isEmpty() -> null
            else -> Pin.hash(pin)
        }
        profileDao.update(
            profile.copy(
                name = name.ifBlank { profile.name },
                avatarId = avatarId,
                isKids = isKids,
                pinHash = pinHash,
            ),
        )
        if (profile.isKids != isKids) {
            launcherIntegration.refreshProfile(profile.id, allowBrowsableRequest = false)
        }
    }

    /**
     * Settings › Watching & recording › Watch history: one switch per section ([type] is Live TV,
     * Movies or Series). The TV launcher's rows are rebuilt at once, so switching one off clears its
     * titles there now rather than at the next start.
     */
    suspend fun setHistoryEnabled(profileId: Long, type: tv.own.owntv.core.model.MediaType, enabled: Boolean) {
        settings.setHistoryEnabled(profileId, type, enabled)
        launcherIntegration.refreshProfile(profileId, allowBrowsableRequest = false)
    }

    /**
     * Give [profile] a picture of its own, taken from [source] — a file the user picked on this
     * device, or one a phone sent over the local network. Returns false when the file turned out not
     * to be a readable image, in which case nothing changes and the drawn tile stays.
     *
     * The picture replaces the drawn tile but does not erase the choice of tile: clearing it later
     * brings back the one the profile already had rather than resetting to the first.
     */
    suspend fun setCustomAvatar(profile: ProfileEntity, source: java.io.File): Boolean =
        apply(profile, avatars.save(profile.id, source))

    /**
     * As above, for a picture that is not a file on disk — the phone's photo picker hands over a
     * content stream, and copying it out to a temporary file first would only be so that this could
     * copy it in again.
     */
    suspend fun setCustomAvatar(profile: ProfileEntity, source: java.io.InputStream): Boolean =
        apply(profile, avatars.save(profile.id, source))

    private suspend fun apply(profile: ProfileEntity, savedPath: String?): Boolean {
        val path = savedPath ?: return false
        profileDao.update(profile.copy(avatarPath = path))
        return true
    }

    /** Drop [profile]'s own picture, returning it to the drawn tile named by its `avatarId`. */
    suspend fun clearCustomAvatar(profile: ProfileEntity) {
        avatars.clear(profile.id)
        profileDao.update(profile.copy(avatarPath = null))
    }

    /**
     * Delete a profile and everything keyed to it, and hand the active slot to a survivor when it
     * was the one on screen. The last profile is never deleted — an app with none has nobody to
     * resolve any content for.
     */
    suspend fun delete(profile: ProfileEntity) {
        if (profileDao.count() <= 1) return
        val activeProfileId = settings.activeProfileId.first()
        val remainingProfileId = profileDao.getAllOnce().firstOrNull { it.id != profile.id }?.id
        runCatching { launcherIntegration.clearProfile(profile.id) }
        // Deleting a profile permanently erases its stored OpenSubtitles login.
        openSubtitlesAccounts.eraseFor(profile.id)
        // …and its picture, which nothing else would ever clean up.
        avatars.clear(profile.id)
        settings.forgetProfile(profile.id)
        customize.clearProfile(profile.id)
        userData.dropPendingForProfile(profile.id)
        profileDao.delete(profile)
        if (activeProfileId == profile.id) settings.setActiveProfile(remainingProfileId ?: -1L)
    }
}

/** How many avatars each app draws. Both shells number them the same, so a profile made on one
 *  device shows the same picture on the other. */
const val PROFILE_AVATAR_COUNT = 10

/** One unlocked profile enters the app immediately; every chooser and PIN case stays gated. */
fun profileGateRequired(profiles: List<ProfileEntity>): Boolean =
    profiles.size > 1 || profiles.singleOrNull()?.pinHash != null

/**
 * Whether the app proper may be shown yet, given what is known so far.
 *
 * Both launch decisions run through this, because getting it wrong shows somebody else's library.
 * [profiles] null is Room not having answered — deliberately different from an answered empty list,
 * which is a fresh install or a restore window and is not permission to enter either. The unlock is
 * bound to an id, so a session that unlocked one profile cannot admit another.
 */
fun shellMayCompose(
    profiles: List<ProfileEntity>?,
    activeProfileId: Long?,
    authenticatedProfileId: Long?,
    gateRequired: Boolean,
): Boolean {
    val loaded = profiles ?: return false
    val active = activeProfileId ?: return false
    if (active < 0L || loaded.none { it.id == active }) return false
    return !gateRequired || authenticatedProfileId == active
}
