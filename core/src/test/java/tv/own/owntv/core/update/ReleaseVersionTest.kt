package tv.own.owntv.core.update

import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test

class ReleaseVersionTest {
    private fun version(value: String) = requireNotNull(ReleaseVersion.parse(value))

    @Test fun stableBeatsPreviewOfSameBase() {
        assertTrue(version("6.0.2") > version("6.0.2-preview.99"))
    }
    @Test fun previewsCompareNumerically() {
        assertTrue(version("2.0.3-preview.100") > version("2.0.3-preview.99"))
        assertTrue(version("2.0.3-preview.1") > version("2.0.2"))
        assertTrue(version("2.0.2") > version("2.0.1-preview.92"))
    }
    @Test fun rejectsUnversionedTags() {
        assertNull(ReleaseVersion.parse("dispatcharr-tv-preview"))
    }
}
