package com.moriafly.universeplayer.lyrics

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import java.util.zip.GZIPInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ExecutableLyricMetadataTest {
    @Test fun windowsExecutableAndDllReadExplicitNativeResources() {
        assertEquals(lyrics, decodeExecutableLyricMetadata(inflate(nativeExe), "exe"))
        assertEquals(lyrics, decodeExecutableLyricMetadata(inflate(nativeDll), "dll"))
    }

    @Test fun elfSharedLibrarySectionAndExecutableNoteAreVisible() {
        assertEquals(lyrics, decodeExecutableLyricMetadata(inflate(nativeSo), "so"))
        assertEquals("[00:04.000]Notes in order", decodeExecutableLyricMetadata(inflate(nativeElf), "elf"))
    }

    @Test fun neverScansArbitraryStringsOrAcceptsMalformedLayouts() {
        assertNull(decodeExecutableLyricMetadata(inflate(rawStrings), "so"))
        assertNull(decodeExecutableLyricMetadata(lyrics.encodeToByteArray(), "exe"))
        val invalidPe = inflate(nativeExe)
        ByteBuffer.wrap(invalidPe).order(ByteOrder.LITTLE_ENDIAN).putInt(60, -1)
        assertNull(decodeExecutableLyricMetadata(invalidPe, "exe"))
        val invalidElf = inflate(nativeElf)
        ByteBuffer.wrap(invalidElf).order(ByteOrder.LITTLE_ENDIAN).putLong(40, Long.MAX_VALUE)
        assertNull(decodeExecutableLyricMetadata(invalidElf, "elf"))
        assertNull(decodeExecutableLyricMetadata(inflate(nativeDll), "so"))
    }

    private fun inflate(text: String): ByteArray =
        GZIPInputStream(Base64.getDecoder().decode(text).inputStream()).use { it.readBytes() }

    private val lyrics = "[00:01.250]Morning\n[00:02.500]清晨歌声\n"

    // Native GNU as/ld/objcopy and MinGW windres/ld fixtures, generated from authored sample lyrics.
    private val nativeExe =
        "H4sIAAAAAAAAA+1Xz2sVRxz/7j5bTDQhx5zsSkXBlsc2KKgXE/IeNPDyg+QFtEXGyb7Jy5r98ZzZBBULvbQHEfTiwZ" +
        "sgghcxB7XBozmWQP+BQntoaC9t6a1QjDM783Z2d1KVILWQ9yWTN/OZ7/czn+/MsPvdyS9uQwUA9vG2vQ2wDtJG4c32" +
        "NW+DHz0fhCd9m4fXrcbm4eaSz5wOjdsUh46HoyhOnAXi0JXI8SOnNj3nhHGLVAcG+o8ojpk6QOvbffDbi0PLcBDgBM" +
        "f+hKP2Adv+FGwlTNiQalya1R3bevqD1FkQyphnfwHP6yJ3dXR8vpONC10AF2BYbcCQ9Rab8I6smpArSVeLyi1LTpkD" +
        "cLFKWzjBKitH+X1Y9Bvlf1Vf+qW5uMpv/w5+lFEPVK6jyq/f9Nt1Yj37X9vG7aK9bz09+29tW9m/jXvWs57tFbPSV/" +
        "+wLO0yEyXBEsdO8bbK20xpXsT18VrFfHlI/B6IEqUB52EWJmAc5qAP5mGKj+ocHYMm/62piLVRgE9yDD+Vxl+67hn3" +
        "s+rISffCZEwjP2r3p9BI9aTrXtha/2br7sOtRzd/ub/Wvyv/vWbVRT8gIOpngJf8qd+2FvEyKfmo2lSYKBMrllkYd+" +
        "tIYaJsrWQ9YbZqAB8byAjoglciYzkeicwYUS3eRHUv3lQSuQ6SSCN30v9ODnmsMtXI96DLaIn8aCB/GMi2WksjA1ZZ" +
        "oWuV9XxulXnOGcilAoJQKwgQkmtmPNfUWhq5Zaz1wGD+zpJfA5UM2TA0/2wgvxvIP1Y59/12ea1hAzlul3lOq67W3L" +
        "D1d6hEsJ3XjBCJWmo39N2I7fL9+UqtZWXIjfRnKMd831D41JbraJ8NxaPX+sEu7/yvBvK3kemBiuxpn2OVctTZSjkK" +
        "V/IKL/MRQmh2fqo5MVlHM3P1+do0mq03psdRY2KuybeFXxb+yYdYgmmSDlGtOT2rZ1ESsNws/+kwSoLYU6i6bd4Spt" +
        "hLCPVZ4vM54cv8awTFi8LPW0ZeHIZ+ssMEJYzQVZLOhPhSTBFbWWBXWUJCtEoo8+NIKvH44leCvNQU8XdA5JEjtMDy" +
        "4l+zEfWpWkHaEsGdvGRJ3MqI5bhjLN3JPEI/4qnErJADI14i+jjw21FIoiK5JpsYa2ZEb3F6XdfxwtGJ5It6PWOc01" +
        "8MFk/4kkx5OKWMhFJNkr87DIcdzsGj6dXyzubPXEpJciz6/LMbmO1qqsEPcZsUZAQxbhGKFgPcZsZF5cHZgex8t+Sc" +
        "SfvmC9NVLx8yrwCRV2OsGRMAAA=="

    private val nativeDll =
        "H4sIAAAAAAAAA+1Yz28UNxR+MwsIQhNxzIkOLWpRQatpVA60hxIlKxFpQ6LsUhUQMs6ssxkyP7b2gAICiUt7qCqVSw" +
        "89o0pcqvZQ1KjH5lgh9R/gwIEILsAVCRGex9755QVyiACh/RRn7c/Pz9+znfVzZs/cgBoA7MCyuQmwBgrH4fW4jmXs" +
        "w3/G4K89dw6sWc07B9rLvnB6PO5yGjoejaI4cRaZwy9Gjh8503MtJ4w7rD46OnJQ+5hvAHR+2AkP/92/AmMAXyD3BD" +
        "75aK9tHwEbG7u04T5dcFqr37aVbomdqTHivArmYAIY13k0dfLxxUrW1lUX4IQOfDwVBnBrC2uwXagnbDXpa9GxZcFp" +
        "OBhdnXdoQnVUjrbbVbY7jj91puzSmFxtt3uAna/sxjWR2o0MsOOCe6DXZF7bfWDabTHcId4RrN8o423rGeLNYlPjZe" +
        "0h3n+kdy9iAu8Jebf2yyFsH8HiyvsD76Sv5CdwRoN6JwhA0LAXMMKihF9+e+KHGGKIbYH8m8d88fq4Su1L/DfIuRVe" +
        "9uzBHHUZZArahNOwADMwBS1stWASZjFRbEIjtVzFnPFwYeRZ1/3S/bw+cdQ9NxvzyI+6Iyk1UT/quuc21r7f+PXWxu" +
        "8/3b/5ZyUZHWJbUV/yAwby/QTwHG/9rrVEV1jFRr9NJORZqFmW6Ue/D0D7qqW1/gPG1gXgY4OZgPzBo5jJgh/FzBuj" +
        "Oljk605mKoq5CspRzvyS/nYKzB/aa878B/kzSjF3DeaxwfTTo1rGjFpVha5V1XPCqvr51mAulBhC8KIlRM2Z+bmi58" +
        "qZn425fjM8/22pV96OjFk3NN8zmEcG88yqxr7brs41bjCf2VU/x3Q119y08/9DKIbaRc0Ec42OXo38bMR29fxc03NZ" +
        "GfNj+rGv4PmmofC2rWLKbda1n3yu/+3qyj8wmKdGpHtrqpbbfFqrjvq6Vh1Fa0WF32GLELJw6mR7ZrZB5luNU9NzZK" +
        "HRnJsizZlWG5cFDws+5YlIKE/SJpluzy3kvSQJRKEXP3qCsyD2NKtPm7dMOfUSxn2R+NgnbYV/hZF4Sdp5K8SLw9BP" +
        "BnRwJhi/xNKekF6IOREXF8VlkbCQXGJc+HGklHg4+WpQlJoy/gBGbTkhi6Io/hUL0Tg5XZK2zGivKFk57mSOVbtnTN" +
        "3LLEI/wlBiUYpBMC+RdRr43SjEJLjkPHc2M9nOHG1h9/qmU6Wtk8GX9XpGu6C/PFh+w1dkqs2pRCSV5k6KZ6eU6VdW" +
        "trjnSkpS8JLvf3YCs1VNNfgh7bKSjCCmHcbJUkC7wjioODjbkMFnS/WZbl9/YPrq1ZfMC0VS4IIZFQAA"

    private val nativeSo =
        "H4sIAAAAAAAAA+2bwUsbQRTGXzYmxAglnhS8eKin0u02EKgKolSlhSqlB0GKhG2yTQLJRjYrJFDooXgT9Oq5l14KOe" +
        "bu32LwH6jHppvd99LNNJsQqCjy/SD59r2Zb+fNzB5nvu6829ViMRLitEF/I6JN1hsjnHtFSe9/jtJ+3xmK5jY2rJQJ" +
        "pB8mQrGq0n1QSyjvj7fMeVVVQr6k93v/IohVbdOwik+b0pdi/XDtFmem8Mk8NX6WerllsEOr7rcvETMd9M70VyijND" +
        "TM2nHVylu267TGvQAAAAAAAAAAwKPk6r4LAAAAAAAAAAAAAAAAAAAAAAAAAB4gv3736n294APbCc7fcJzkuMNxmuMn" +
        "rHOsi3dYY5iPhrFmvNSzOeNor+7YFbuU9lNZPWcYR93OaffyR/fn2fX3dnrse4Iz68nB+Xah7xp5Hj2/fbi/tff2tX" +
        "IwXW+0aq75yVPXCbQsTyX7RC+bjTLpxZbtdQvUdUh3raZLulXOf3bMmuXnzVqlQHq15VQKjf+xTkve77bXq2scy/6K" +
        "PuW8tKdomBUK9lbaZf9F5XpFnIK1FL98B8+5TfzyPYnK9yPElDhH4TsFFHnfIsq/zjkZf9K9C3X+Ozx2nOOo+xDSLn" +
        "4pc39ETT68cM+U9Kj5aPQvBvvfcDzL/dT1nw3VFqbJ/oUJ489H+M/ZfzDB/weNhAKSqDMAAA=="

    private val nativeElf =
        "H4sIAAAAAAAAA+2Yu0rEQBSGT+LuuhZCVixEQdbWIkwhulgsAVEQFgutRCQkZnADu4lkpjCVr+QjCD6RnZ1O5rIkQ+" +
        "KlPx9Mzpyf85/JrZl5OZ9duI4DBhemIDMvkHmg9floVSK0iagLYAB9WduDOkEjvurMRPBUqHz9Wm7WM9HckWP5EARB" +
        "EARBEARBEAT5P+9irIuxC2qvPbu9vjy7Abgj5JQc+YSQ+6ucUzZOs3FeJLT4pZ86D/j4svWhvLrgW/qW1rctfR+qLb" +
        "/oNg4a+qHRvaZ+0lG/2aFDJp7Kz2FRFulDSLNEz2L6mGYQhjFjIeNRwYFFy6cFFSW8KCGkScQjAJ+VSx7FIvJCxbmZ" +
        "cfrMwZftZUv28wv7I3ug3u3ACKvzEhUcq97OD0B9Z5ue9hNbb+nntvgn2v9W81VjqPMdHTfEWGvxf2r/tGW9OqMO/7" +
        "E+l7L/K9v/Dd+Wa2joEgAA"

    private val rawStrings =
        "H4sIAAAAAAAAA+2bwUsbQRTGXzYaTAKSnlrw4sGeittVCNQKoliLhSZIb6FIWHVrAmYjmykYEHoo3gr22nMvXoQcvf" +
        "dvMeQfaI7Gze576WbMGgRFKd8Pkm/fm/l23szscebbxsf3RiJBQpJW6F9EtMrasaK5N5Ty/7OUCfpOUDzdxLBSLpR+" +
        "OBmJdZXug1oi+WC8Wc7rqhPxpfzf1usw1rVFwyo+446+KdZPl2pv4g4+mafBz1Ivtwx2aEl9P46Z6aB3rr9COa2hYd" +
        "cOD5yy4yqvedsLAAAAAAAAAAD8l/x57AIAAAAAAAAAAAAAAAAAAAAAAACAJ8jfq169rz/5wPYk5zscpzi+4DjD8TRr" +
        "lvXFA9YY5bNlvbUWzMW8tV2oe27V3c8EqUUzb1nb7YuT9q+z9vmPy9+tzK3vCc+spwbn24W+a+R59PK7UnGt8GFdO5" +
        "huNpo1Ze/4qrxQK/K07341K3ajQuZe0/W7hao8MpVzpMh0KuUvnl1zgrxdq+6SaXs7VeXZ93Difcb/dXu9usGx7K/o" +
        "HOelfYqGeUnh3kq77L+oXK9IUriW4pfvYJ7bxC/fk6h8P0JCi/MUvVNAsfct4vzLnJPxx9270Oe/wWMnOY67DyHt4p" +
        "cyiyNqCuCFe6WlR83HoJtY7N/kOM399PVPR2qLcsT+52PGfxbjP2V/aYz/GtSiuJqoMwAA"

}
