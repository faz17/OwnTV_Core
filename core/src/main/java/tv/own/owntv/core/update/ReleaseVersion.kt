package tv.own.owntv.core.update

/** The fork publishes X.Y.Z and X.Y.Z-preview.N. Stable wins over a preview of the same base. */
internal data class ReleaseVersion(
    val major: Int, val minor: Int, val patch: Int, val preview: Int?,
) : Comparable<ReleaseVersion> {
    override fun compareTo(other: ReleaseVersion): Int {
        val base = compareValuesBy(this, other, { it.major }, { it.minor }, { it.patch })
        if (base != 0) return base
        return when {
            preview == null && other.preview == null -> 0
            preview == null -> 1
            other.preview == null -> -1
            else -> preview.compareTo(other.preview)
        }
    }

    companion object {
        fun parse(value: String): ReleaseVersion? {
            val parts = value.split('-', limit = 2)
            val numbers = parts[0].split('.').map { it.toIntOrNull() ?: return null }
            if (numbers.size != 3 || numbers.any { it < 0 }) return null
            val preview = if (parts.size == 2) {
                val suffix = parts[1].split('.')
                if (suffix.size != 2 || suffix[0] != "preview") return null
                suffix[1].toIntOrNull()?.takeIf { it >= 0 } ?: return null
            } else null
            return ReleaseVersion(numbers[0], numbers[1], numbers[2], preview)
        }
    }
}
