package com.moriafly.universeplayer.lyrics

import java.nio.file.Files
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class YargSongLyricsTest {
    @Test fun opensMaskedSngV1MembersWithoutReturningAudio() {
        withPackage(sample) { channel ->
            val members = readYargSongLyricMembers(channel)
            assertEquals(setOf("notes.chart", "notes.mid"), members.keys)
            assertEquals("MThd-test", members.getValue("notes.mid").decodeToString())
            val lyric = parseLyrics(members.getValue("notes.chart").decodeToString()).single()
            assertEquals("Hello", lyric.text)
            assertEquals(500L, lyric.timeMillis)
            assertEquals(1000L, lyric.endMillis)
        }
    }

    @Test fun rejectsForeignAndTruncatedFiles() {
        withPackage("SNGPKG".encodeToByteArray()) {
            assertTrue(readYargSongLyricMembers(it).isEmpty())
        }
        withPackage(sample.copyOf(sample.size - 1)) {
            assertTrue(readYargSongLyricMembers(it).isEmpty())
        }
    }

    private fun withPackage(bytes: ByteArray, test: (java.nio.channels.SeekableByteChannel) -> Unit) {
        val path = Files.createTempFile("lyrics", ".yargsong")
        try {
            Files.write(path, bytes)
            Files.newByteChannel(path).use(test)
        } finally {
            Files.deleteIfExists(path)
        }
    }

    // Synthetic package generated using the documented SNG writer layout and unsimplified
    // upstream YARG wrapper arithmetic. Includes arbitrary audio bytes before both chart members.
    private val sample = Base64.getDecoder().decode(
        "WUFSR1NPTkfKgYKDhIWGh4iJiouMjY6Plmw88MKXGuStdsGJVR3psW01AcmVXSnxrXXHmGEq87yFThfgqXI7BM2WlCjxuoNMFd6o" +
        "cDkCy5RdJucJ3qh4+gLTnNjKklsk7bZ/txHao2w1/seHt38/F85kai8FYTP8xY5XIOn5f0QN1p9oMfMh6amBOM7ammom8ewv+MGK" +
        "UxzlMHtACdKbZC1Lw4hRGuOsdcCIVBzosGw0AMiUXCjwrHRQGOSseED8xJBYJOy4gDwE4Kh0PAjQjFQg6LR8SBDMlHA4BMyYYBzk" +
        "sHhEDNigXCQAyJRcKPCsdEAI1JxoMOy0kFgk7LiAPATQmGQs+MB8RCDotHxIEMyUYCj0vIhQDNSweEQM2KBcJPC4hEwY4JxkQAjU" +
        "nGgw7LSASBTcqHAs9NCYZCz4wHxEENikbDgAvIRgKPS8iFAM1KBoNPzIkEwU8LiETBjgnGQw+MSMWCDcpIBIFNyocCz0wIhUHOiw" +
        "bDQQ2KRsOAC8hFAY5Kx4QPzEoGg0/MiQTBTgqHQ8CNCMVDD4xIxYINykcDjepmoyBs7Cik4W2qJ2PgLKjlYa4rZ+UhrepmoyBs6S" +
        "Wj4GypJmLuKqbjb6wpZeIuqudjoC1p5yOv7GilIm7rJ6nmYq8saOAsqOVhritn5CCs6WWiL2vpJaHuaqckYO0pp+RgrSpm4i6q52" +
        "OgLWnmIq7rZ6Qhbesno+BsqSZi7yul4m6rKGTkIKzpZaIva+gkoO1ppiNv7Sml4m6rKGThLavoZKEuauYirutnpCFt6iai72uoJW" +
        "HvK6fkYK0qZuMvoe5qpyRg6CSg7WmmI2/sKKThbaonY+EtqeZiryxo5SGv7GilIm7qJqLva6glYe4qpuNvrCll4y+r6GJOyweEwU" +
        "2KBkLBDYvIRIENScYCj8xIhQFNzAiEwU2KCETBDYrHQ4AMSMcDjcpGgw9LyASBzkqHA0/OCobDT4wOSscDgM1JhgJOzQmPzEiFAU" +
        "3KBoPATIkFQcAMiMVBjgxIxQGOy0eEAEzLB4HOSocDT8wIhcJOiwdDwg6Kx0OACkbDD4zJRYIOSskFg8BMiQVBzgqHxECNCUXEAI" +
        "zJRYIATMkFgs9LiARAzwuFwk6LB0PADInGQo8LR8YCjstHhAZCzwuIxUGOCkbFAYfEQI0JRcIOi8hEgQ1JyASAzUmGBEDNCYbDT4" +
        "wIRMMPicZCjwtHxACNykaDD0vGoy/saSWibuuoI+BtKaZi76wq52QgrWnmoy7raCShbeypJeJvK6hk4a4p5mMvrGjloizpZiKva+" +
        "ilIO1qJqNv4q8r6GUhrmrnpC/saSWibuuoLutoJKFt6qci72wopWHgrSnmYy+saOWiLepnI6Bs6aYg7Womo2/sqSThbiqnY+6rJ+" +
        "RhLapm46Ar6GUhrmrnpCLvbCilYe6rJuNgLKll5KEt6mcjoGzppiHuayekYO2qJOFuKqdj4K0o5WIuq2fqpyPgbSmmYu+sJ+RhLa" +
        "pm46Am42AsqWXiryrnZCCtaeilIe5rJ6Rg7aol4m8rqGThrijlYi6rZ+ShIj5dajJyn1sIQe7+CqfhGxyTc4Mu2+ik4Y0Jth+MiG" +
        "WivvgLoWKvvarlY23bd6Ox66hkDnwHBOYcyocD8IzZZxZ/cP0opICM+ZJDjUzq2GPhSEqnXwvXxCGdyLfET81JeSNzn+zoVZI4eZ" +
        "YOOfaz0IFLltK/S+zKlZIfavez3py5Ix4sV/UhH0p1MmrU5o3A=="
    )
}
