package com.photoslim.media

import org.junit.Assert.assertEquals
import org.junit.Test

class CollisionNamerTest {

    @Test fun replacesExtension() {
        assertEquals("IMG_20261216_101010.heic", CollisionNamer.heicName("IMG_20261216_101010.jpg"))
        assertEquals("a.b.heic", CollisionNamer.heicName("a.b.JPEG"))
        assertEquals("noext.heic", CollisionNamer.heicName("noext"))
    }

    @Test fun freeNameKept() {
        assertEquals("x.heic", CollisionNamer.resolve("x.heic", setOf("y.heic")))
    }

    @Test fun collisionsGetSuffixCaseInsensitive() {
        assertEquals("x_1.heic", CollisionNamer.resolve("x.heic", setOf("X.HEIC")))
        assertEquals("x_3.heic", CollisionNamer.resolve("x.heic", setOf("x.heic", "x_1.heic", "x_2.heic")))
    }
}
