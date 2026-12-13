package com.moriafly.universeplayer.lyrics

import java.io.ByteArrayInputStream
import java.util.Base64
import java.util.zip.GZIPInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OutlookLyricFixtureTest {
    @Test fun importsNativeOutlookDataAttachmentNotTheUnrelatedBody() {
        val bytes = GZIPInputStream(ByteArrayInputStream(Base64.getDecoder().decode(msgFixture))).use { it.readBytes() }
        assertEquals("[00:01.20]Moon actual MSG fixture", decodeEmailLyrics(bytes, "msg")?.trim())
        assertNull(decodeEmailLyrics(bytes.copyOf(bytes.size - 16), "msg"))
    }

    // Self-authored CFB with genuine MS-OXMSG property and attachment streams; written by Apache POI.
    private val msgFixture =
        "H4sIAAAAAAACA+1Vu07DMBQ9aWklJAZgYGAyYmOonDIgASOPqQtILAhV6QOo1CaoSRHd+BU+gS+hnwAfQsNx4oKFWtWpkAC1x7J9" +
        "fWPf49ym9wxe1l6fnjff8A0HyGMYL6No+BxzwyqQ075hHMej5/EC/wpnCNgiCBzD59xFH1mwgYIziuVYnsmzP+rNVbY7sgYcm5wj" +
        "tDiH9N4n65DrgDdzUYIcE0si56h4S/rbs723wBd/iB5qHCPcaJ4qu8Qu9pLZxcnEODvkN/Npw61efWUKv5swSyv+nPG/s+FX+y+0" +
        "rfL2znNDoy8wPxj95nldxxffwHwBY/TdrOPTzldYu1SNrs+o/Ues7oL1PdUgpT9NeIkd0G4wss+1UiWBDq0W2rRqfNpIfB7ZBX19" +
        "7lG3CFk/s9ykk+ifz1NtRsj+FpdS7ku3VJZXlSDwhVePel5bVM5PxXXrIep1mxny/xtQ+qPyHXGs43aC7laxbehR2lIcwvnUv8KM" +
        "/OP0L9VeO/0tZtQ/pXnrVvyu7uUf1X+Vpy38DXwA1DU/WwAMAAA="
}
