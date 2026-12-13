package com.moriafly.universeplayer.lyrics

import java.io.File
import java.util.Base64
import java.util.zip.GZIPInputStream
import org.junit.Assert.assertEquals
import org.junit.Test

class ScientificLyricFilesTest {
    private fun check(name: String, encoded: String, expected: String?) {
        val extension = name.substringAfterLast('.')
        val file = File.createTempFile("science-lyrics", ".$extension")
        try {
            // Small fixtures written by NumPy, SciPy, libhdf5 and libnetCDF respectively.
            val compressed = Base64.getDecoder().decode(encoded)
            file.writeBytes(GZIPInputStream(compressed.inputStream()).use { it.readBytes() })
            assertEquals(name, expected, decodeScientificLyricFile(file, extension))
        } finally {
            file.delete()
        }
    }

    @Test
    fun nativeScienceContainers() {
        check("numpy.npy",
                "H4sIAAAAAAACA5vsF+obEMnIUMZQrZ6SWpxcpG6loG4TaqGuo6Cell9UUpSYF59flJIKEndLzClOBYoXZyQWpAL5GkY6mjoKtQoU" +
                "AC43BgaGTCAuAuJiIC4BYgUgfgMUMAxlYAgGslOBOBmI84E4D4hToGq8vzAyAADs6XY4wAAAAA==",
            "First 独唱\nSecond 👋")
        check("bytes.npy",
                "H4sIAAAAAAACA5vsF+obEMnIUMZQrZ6SWpxcpG6loF4TbKiuo6Cell9UUpSYF59flJIKEg8pKk0FChdnJBakArkaRjoKRpo6CrUK" +
                "5AMuR2cnFwATCC0YhAAAAA==",
            "AB\nCD")
        check("object.npy",
                "H4sIAAAAAAACA5vsF+obEMnIUMZQrZ6SWpxcpG6loF7jr66joJ6WX1RSlJgXn1+UkgoSdkvMKU4FihdnJBakAvkahjqaOgq1CpQA" +
                "rgaWqbMZIKBHLK80t6BSLz45vyhVL7c0pyQzsagosXJKD098UWpyfl5xSVFpcsmUyVN6WMEqp/Sw56VAlEye4s3QOsWZMWlK+5Sg" +
                "KRrejN6MrVMymHtYU0oqC1JBWpj8LaZ0dkBkmXsYa6b4+fl5/QcCMOFtXzIlqTN2Sg9/bmlxiUJefolCCtDKlNQpiUAJPQANFqZU" +
                "JgEAAA==",
            null)
        check("lyric.npz",
                "H4sIAAAAAAACAwvwZmbRZWBg4ABiRYbVv/8d/A8FXAwiDDmVRZnJxXp5BZWMDAIMBxggIBVKz34j/kpa4OSJgGMBa+dNipoTsyRv" +
                "6YI84ayF6xYvmDctPiRoygzx+fFTJnEJlXuf0fRj7RJPVxFbwvRTys1qlhXXVi4RBj17NrY2BoU+piRWBT3GRyEK6xo2NS/8k6Jw" +
                "jv2RjYJfogMDQwCKA/dMDO2DOZAT6MC8/MziVJj7ZkDd5YvXfZMzCbrvGNx9bmwcCU2XzgRIAd3ByKTLjBpUoIAABQoXAwI0MIJI" +
                "RMCh6wP5AORAkGM5UfQtBJJw/wR4s7KBhJmAMB9Ia4KNBQC1/F2NrgEAAA==",
            "NPZ text\nSecond")
        check("uncompressed.mat",
                "H4sIAAAAAAACA/N1DPFxdFIw1TNQ8HUM0U3LzElVCMhJLEnLL8q1UijIL86s0FFwLkpNLElNUcjPs1Lwzc9TcElNVjA0UTAwtDIw" +
                "tTI2VzAyMDJjIAMwevryAakAIGYDYg4gZoFKsUL5TFCaEaomp7IoM7mYgUEAyBYHYrfgzNSi5OL8kjyFlOfdaxSeTtn4Yf7EbgYA" +
                "E70u+tgAAAA=",
            "First 独唱\nSecond 👋")
        check("compressed.mat",
                "H4sIAAAAAAACA/N1DPFxdFIw1TNQ8HUM0U3LzElVCMhJLEnLL8q1UijIL86s0FFwLkpNLElNUcjPs1Lwzc9TcElNVjA0UTAwtDIw" +
                "tTI2VzAyMDJjIAMwevryAylXIK6Y8zg5IYGDIclM4RlDkhgbR0Lrp5kLTJRDfP1SA9OKDJmbGSbo8h3JOzhzpevJoz9VK7k0z+++" +
                "rmEzd9PHw3867/IwiIXwPQYZZoxhmB3YMMnGGZJezUc+fTLuDm404Rfwdjjq2MDpZeycydDYxXQLALiTO+4IAQAA",
            "First 独唱\nSecond 👋")
        check("classic.nc",
                "H4sIAAAAAAACA3N2cWNkgAAuIGYCYpai/PJiKJu1PDOlJAMiz8qAANxADNLHllNZlJlcDBZjgsoxIqkDifEAcUZaZlFxSWJ6YmYe" +
                "AwMAfvltv3QAAAA=",
            "first\nagain")
        check("64offset.nc",
                "H4sIAAAAAAACA3N2cWNiYGAAYS4ozVKUX17MAAGs5ZkpJRlQNgMCcAMxIxBzJCcWlGTm5xVD9TJAxWGACUlfTlpmUXFJYnpiZh4A" +
                "LzFFPHYAAAA=",
            "first\nagain")
        check("legacy.h5",
                "H4sIAAAAAAACA+v0cHHj5ZLiYgABDg4GFgYBBmTwHwoUOFD5MPkEKM0IpTug9AommDgjWE4CKi4INR9dXUiQqytI9X80ALPHgAVC" +
                "czCMgpEIPFwdA0B0BJQPS6UnmFDV5VQWZSYXI9KjB4X2MjKwQcxihPEhKZmRESIAsx5GMwNTKEhGWADiRlYon4mJiRGSfiH6mRlh" +
                "SVkBxT4hqDBI8ZVDctmInDI4QLCfvwsoR8PyoQLzaNocBaNgyJarLm4KT3Y0IPJ3anJ+XgpCHgDy3jVcIAgAAA==",
            "HDF 一\nSecond")
        check("new.h5",
                "H4sIAAAAAAACA+v0cHHj5ZLiYubgYICB/1CgABUygIoLS/639PdwCWJSuHJILhsZVzAJIWuEAS4mBkYGBjZBBiDFllNZlJlcfBhm" +
                "iTMDNQDHDtubYCcpojuJgZFRhIGBiZGRkQmqFkYzczAwCgswMAARAyvQhcxcHEDXszAyQL2rADN8D8OQBhLCORYMo2AUjIJRMApG" +
                "ATYArP4VnuxogPODU5Pz81IQ8gBbGo7tIAgAAA==",
            "HDF 一\nSecond")
        check("native4.nc",
                "H4sIAAAAAAACA+1VS2/TQBAe23GwLPcBNYQiEKZUHCCK2iaBIhFEcBwSkQdKipAQUuTWDrGU2pVtGnHizLV/AyQuXJH4Ady4cEMc" +
                "EMdeuBevdzcvmkMviEr7ybKzO7uz33wzs3lbKZXn5EsyL0lAcUQgX8TjNTL//f4dsVkptXjlI78SzwjC1JZpyDxwyL64iN5fRbx6" +
                "j54U2yAZn8MlODIrDhwr7GV5PEouYysZQrL/2nd2ggE5+vxlSCAm3EwOQHZaq78PYvpzmxynohme4zjqln4FFbE6e+1q7BZAg5QE" +
                "qTeIVhyLIONYPmAzHMAkj8RMHsqt2D8kQUJL9Vqx3YYlJA45vlStG412tdnotPVizQDlOVJIABFvaBTrRrz+AVm/1XMCLXpMzbVD" +
                "vVTWLGfXdgPHc7XtV6HmeuHItG/6jrndtzMaxQYgQnzkfx4U5L/TsMMdq5srObuOBYtRPVAF+GFpXKm/P/pbQ5Em7oQaFsVTrmH+" +
                "ZBriAhc6D59iDdMctxpryI/qUJyqx6GmEtq+RLyIZ2Idb8YepXOAO4D0qzwlJz9bTgPLqUbs1RF73fN8y3HN0A4mYzimX2gbKy+w" +
                "0AtRKtTxPNSq7S1YJilKIbozOg/HMvo9PkZr3m3+/NXUK49puDQIenEpfRQKYrCGGLSMstEyGrqBGdzmMQPLDM3ADkdUhgkHCdnH" +
                "Y+UmrikAeudQXP92oX8cI/WfM6LjTzd+eIhRMoUvTco04XuD4JDSIlmfxz3RaehPfG/P9kMnyjeqsBWi+L7tIxqFjbQbF0Yhl7mb" +
                "yaZ7VjdfWM+s5zL5Z1+a94Dh9OKR3qzhf+jJQqJNdTjVpHQ+y0/6+bzAtGRgYGBgYGBgYGBgYGBg+F/RdfwgNF+ajvsHQxpolAoY" +
                "AAA=",
            "first\nagain")
        check("variable.h5",
                "H4sIAAAAAAACA+v0cHHj5ZLiYubgYICB/1CgIAHhG0DFn2TfY/f3cAliUrhySC4bGVcwCSFrhAEuJgZGBgY2QQYgxZZTWZSZXHwY" +
                "ZokzAzUAxw7bm2AnKaI7iYGRUYSBgYmRkZEJqhZGM4swMEoyMjIIANkgzAgxiYEV6FpmJg6gT1gYGaChoQCzaAPDkAP1D+IEGEbB" +
                "KBgFo2AUjAJsgB1UyXEgKkg2JD6oYnR39vcBV5ACCDEGqDoQCE5Nzs9LQVSu7FAa2KxQeLKjAW7PAf7RsB4Fo2AUjIJRMApGwSgY" +
                "BaNgFIyCUTAKBisAADtKbtkgGAAA",
            "HDF 一\nSecond")
    }
}
