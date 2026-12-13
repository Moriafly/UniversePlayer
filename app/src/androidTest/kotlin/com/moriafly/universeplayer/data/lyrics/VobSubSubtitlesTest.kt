package com.moriafly.universeplayer.data.lyrics

import com.moriafly.universeplayer.lyrics.vobSubCues
import org.junit.Test

class VobSubSubtitlesTest {
    @Test
    fun fragmentedDvdSubtitleUsesTheSelectedTrack() {
        fun pes(stream:Int, payload:ByteArray) = byteArrayOf(0,0,1,0xbd.toByte(),0,(4+payload.size).toByte(),0x80.toByte(),0,0,stream.toByte())+payload
        val palette = List(16){ if(it==1) "ff0000" else "000000" }.joinToString(", ")
        val index = "# VobSub index file, v7\npalette: $palette\nlangidx: 0\nid: en, index: 0\ntimestamp: 00:00:01:234, filepos: 000000000"
        fun hex(s:String)=s.replace(" ","").chunked(2).map{it.toInt(16).toByte()}.toByteArray()
        val spu=hex("00 24 00 06 90 90 00 00 00 1e 01 03 32 10 04 00 f0 05 00 00 01 00 00 01 06 00 04 00 05 ff 00 5a 00 1e 02 ff")
        val packet=pes(0x20,spu.copyOfRange(0,12))+pes(0x21,hex("00 08 00 04"))+pes(0x20,spu.copyOfRange(12,spu.size))
        val cue=vobSubCues(index,packet).single()
        check(cue.startMillis==1234L && cue.endMillis==2258L)
        check(cue.width==2 && cue.height==2 && cue.pixels.all{it==0xffff0000.toInt()})
        check(vobSubCues(index,packet.dropLast(2).toByteArray()).isEmpty())
        check(vobSubCues(index,byteArrayOf()).isEmpty())
        for (i in packet.indices) {
            val corruption=packet.copyOf()
            corruption[i]=0xff.toByte()
            vobSubCues(index,corruption)
        }
    }
}
