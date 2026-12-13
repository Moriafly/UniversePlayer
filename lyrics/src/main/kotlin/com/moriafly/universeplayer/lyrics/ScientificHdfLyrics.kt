package com.moriafly.universeplayer.lyrics

// HDF Group File Format Specification: superblock, compact links, legacy symbol tables, and fixed datasets.
private val hdfMagic = byteArrayOf(0x89.toByte(), 0x48, 0x44, 0x46, 0x0d, 0x0a, 0x1a, 0x0a)
internal fun hdfSignature(data: ByteArray): Int {
    var start = 0
    while (start <= data.size - hdfMagic.size) {
        if (hdfMagic.indices.all { data[start + it] == hdfMagic[it] }) return start
        start = if (start == 0) 512 else start * 2
    }
    return -1
}

internal fun readHdfLyrics(data: ByteArray, netcdf4: Boolean = false): String? {
    val base = hdfSignature(data)
    if (base < 0) return null
    return HdfFixedLyrics(data, base).extract(netcdf4)
}

private class HdfFixedLyrics(private val bytes: ByteArray, private val base: Int) {
    private val superblock = SciInput(bytes, true, base + 8)
    private val version = superblock.int(1)
    private val new = version in 2..3
    private val offsetWidth: Int
    private val sizeWidth: Int
    private val root: Int

    init {
        require(new || version in 0..1)
        if (!new) superblock.skip(4)
        offsetWidth = superblock.int(1)
        sizeWidth = superblock.int(1)
        require(offsetWidth in setOf(2, 4, 8) && sizeWidth in setOf(2, 4, 8))
        if (new) {
            val flags = superblock.int(1)
            require(flags == 0)
            require(superblock.int(offsetWidth) == base)
            superblock.skip(offsetWidth)
            val eof = superblock.int(offsetWidth)
            require(eof in (base + 8)..bytes.size)
            root = address(superblock)
        } else {
            superblock.skip(if (version == 1) 13 else 9)
            require(superblock.int(offsetWidth) == base)
            superblock.skip(offsetWidth)
            val eof = superblock.int(offsetWidth)
            require(eof in (base + 8)..bytes.size)
            superblock.skip(2 * offsetWidth)
            root = address(superblock)
        }
    }

    private fun address(input: SciInput): Int {
        val address = input.int(offsetWidth)
        require(address in 0..bytes.size - base)
        return base + address
    }

    private data class Message(val type: Int, val flags: Int, val body: SciInput)
    private fun messages(at: Int): List<Message> {
        val source = SciInput(bytes, true, at)
        val modern = at <= bytes.size - 4 && String(bytes, at, 4, Charsets.US_ASCII) == "OHDR"
        val length: Int
        val n: Int
        var messageTrack = false
        if (modern) {
            source.skip(4)
            require(source.int(1) == 2)
            val flags = source.int(1)
            require(flags and 0xc0 == 0)
            if (flags and 0x20 != 0) source.skip(16)
            if (flags and 0x10 != 0) source.skip(4)
            messageTrack = flags and 4 != 0
            length = source.int(1 shl (flags and 3))
            n = SCI_ITEMS
        } else {
            require(source.int(1) == 1)
            source.skip(1)
            n = source.int(2)
            require(n in 1..SCI_ITEMS)
            source.skip(4)
            length = source.int(4)
            source.skip(4)
        }
        val end = source.pos.toLong() + length
        require(length in 1..SCI_BYTES && end <= bytes.size)
        val first = SciInput(bytes, true, source.pos, end.toInt())
        return buildList {
            var count = 0
            var total = length
            val minHeader = if (!modern) 8 else if (messageTrack) 6 else 4
            val chunks = ArrayDeque<SciInput>()
            val visited = hashSetOf(at)
            chunks.add(first)
            while (chunks.isNotEmpty()) {
                val chunk = chunks.removeFirst()
                while (chunk.pos <= chunk.end - minHeader) {
                    require(++count <= n)
                    val type = chunk.int(if (modern) 1 else 2)
                    val size = chunk.int(2)
                    val flags = chunk.int(1)
                    if (!modern) chunk.skip(3) else if (messageTrack) chunk.skip(2)
                    val start = chunk.pos
                    chunk.skip(size)
                    val body = SciInput(bytes, true, start, chunk.pos)
                    if (type == 16) {
                        require(flags and 2 == 0 && visited.size < 64)
                        val location = address(body)
                        val size = body.int(sizeWidth)
                        require(size in 1..bytes.size - location && size <= SCI_BYTES - total)
                        require(visited.add(location))
                        total += size
                        if (modern) {
                            val marker = SciInput(bytes, true, location, location + size - 4)
                            require(marker.ascii(4) == "OCHK")
                            chunks.add(marker)
                        } else chunks.add(SciInput(bytes, true, location, location + size))
                    } else if (type != 0) add(Message(type, flags, body))
                }
            }
        }
    }

    private fun directLink(msg: Message): Pair<String, Int>? {
        val input = msg.body
        require(msg.flags and 2 == 0 && input.int(1) == 1)
        val flags = input.int(1)
        require(flags and 0xe0 == 0)
        val kind = if (flags and 8 != 0) input.int(1) else 0
        if (kind != 0) return null // never follow soft/external links
        if (flags and 4 != 0) input.skip(8)
        if (flags and 16 != 0) input.skip(1)
        val size = input.int(1 shl (flags and 3))
        require(size in 1..1024)
        val name = strictUtf8(input.bytes(size))
        if (name !in lyricNames) return null
        return name to address(input)
    }

    private fun legacyLinks(msg: Message): List<Pair<String, Int>> {
        require(msg.flags and 2 == 0)
        val node = address(msg.body)
        val heapAt = address(msg.body)
        val heap = SciInput(bytes, true, heapAt)
        require(heap.ascii(4) == "HEAP" && heap.int(1) == 0)
        heap.skip(3)
        val heapSize = heap.int(sizeWidth)
        heap.skip(sizeWidth)
        val dataAt = address(heap)
        require(heapSize <= bytes.size - dataAt)
        val scan = ArrayDeque<Pair<Int, Int>>()
        val visited = mutableSetOf<Int>()
        scan.add(node to 0)
        return buildList {
            var symbols = 0
            while (scan.isNotEmpty()) {
                val (position, depth) = scan.removeFirst()
                require(depth <= 16 && visited.size < SCI_ITEMS && visited.add(position))
                val i = SciInput(bytes, true, position)
                require(i.ascii(4) == "TREE" && i.int(1) == 0)
                val level = i.int(1)
                val children = i.int(2)
                require(children <= SCI_ITEMS)
                i.skip(2 * offsetWidth)
                repeat(children) {
                    i.skip(sizeWidth)
                    val pointer = address(i)
                    if (level > 0) {
                        require(scan.size < SCI_ITEMS)
                        scan.add(pointer to depth + 1)
                    } else {
                        val leaf = SciInput(bytes, true, pointer)
                        require(leaf.ascii(4) == "SNOD" && leaf.int(1) == 1)
                        leaf.skip(1)
                        repeat(leaf.int(2)) {
                            require(++symbols <= SCI_ITEMS)
                            val linkName = leaf.int(offsetWidth)
                            val offsetPos = leaf.pos
                            leaf.skip(offsetWidth)
                            val cache = leaf.int()
                            leaf.skip(20)
                            require(linkName < heapSize)
                            val first = dataAt + linkName
                            var end = first
                            while (end < dataAt + heapSize && end - first < 1024 && bytes[end] != 0.toByte()) end++
                            require(end < dataAt + heapSize && bytes[end] == 0.toByte())
                            val name = strictUtf8(bytes, first, end - first)
                            if (name in lyricNames && cache == 0) add(name to address(SciInput(bytes, true, offsetPos)))
                        }
                    }
                }
            }
        }
    }

    private fun variableStrings(start: Int, items: Int): String? {
        val cache = mutableMapOf<Int, Map<Int, Pair<Int, Int>>>()
        var heapBudget = SCI_BYTES
        var stringBudget = SCI_TEXT
        val values = SciInput(bytes, true, start)
        return textRows(List(items) {
            val count = values.int()
            if (count == 0) {
                values.skip(offsetWidth + 4)
                ""
            } else {
                require(count <= stringBudget)
                stringBudget -= count
                val heapAt = address(values)
                val objectId = values.int()
                val entries = cache.getOrPut(heapAt) {
                    require(cache.size < 32)
                    val heap = SciInput(bytes, true, heapAt)
                    require(heap.ascii(4) == "GCOL" && heap.int(1) == 1)
                    heap.skip(3)
                    val size = heap.int(sizeWidth)
                    require(size <= heapBudget && size in (heap.pos - heapAt)..(bytes.size - heapAt))
                    heapBudget -= size
                    val collection = SciInput(bytes, true, heap.pos, heapAt + size)
                    buildMap {
                        while (collection.pos <= collection.end - 8 - sizeWidth) {
                            require(this.size < SCI_ITEMS)
                            val index = collection.int(2)
                            if (index == 0) break // the free-space record has a different size convention
                            collection.skip(6)
                            val length = collection.int(sizeWidth)
                            val offset = collection.pos
                            collection.skip(length)
                            collection.skip(collection.aligned(length, 8))
                            require(put(index, offset to length) == null)
                        }
                    }
                }
                val (offset, length) = entries[objectId] ?: error("missing HDF string")
                require(count == length)
                strictUtf8(bytes, offset, count)
            }
        })
    }

    fun extract(netcdf4: Boolean): String? {
        val rootMessages = messages(root)
        val matches = rootMessages.flatMap {
            when (it.type) {
                6 -> listOfNotNull(directLink(it))
                17 -> legacyLinks(it)
                else -> emptyList()
            }
        }
        val (_, location) = matches.singleOrNull() ?: return null
        require(location != root)
        val dataset = messages(location)
        if (dataset.any { it.type in setOf(7, 11) }) return null // external storage or filter pipeline
        fun message(type: Int): SciInput {
            val item = dataset.single { it.type == type }
            require(item.flags and 2 == 0)
            return item.body
        }
        val dt = message(3)
        val kind = dt.int(1) and 0xf
        val padding = dt.int(1)
        val charset = dt.int(1)
        dt.skip(1)
        val width = dt.int()
        if (width !in 1..SCI_TEXT) return null
        when (kind) {
            3 -> if (padding and 0xf > 2 || padding ushr 4 !in 0..1) return null
            9 -> if (padding and 0xf != 1 || charset !in 0..1 || width != 8 + offsetWidth) return null
            else -> return null
        }
        val sp = message(1)
        val spaceVersion = sp.int(1)
        val rank = sp.int(1)
        val flags = sp.int(1)
        require(rank in 0..2 && flags and 0xfc == 0)
        if (spaceVersion == 1) sp.skip(5)
        else require(spaceVersion == 2 && sp.int(1) == if (rank == 0) 0 else 1)
        val dimensions = List(rank) { sp.int(sizeWidth).also { require(it in 1..SCI_ITEMS) } }
        val items = dimensions.fold(1, Int::times)
        if (items !in 1..SCI_ITEMS || items.toLong() * width > SCI_TEXT) return null
        val ly = message(8)
        val layoutVersion = ly.int(1)
        require(layoutVersion in 3..4)
        val storageClass = ly.int(1)
        val contentLength = items * width
        val start = when (storageClass) {
            0 -> {
                require(ly.int(2) == contentLength && ly.end - ly.pos >= contentLength)
                ly.pos
            }
            1 -> {
                val pos = address(ly)
                require(ly.int(sizeWidth) == contentLength)
                pos
            }
            else -> return null
        }
        require(start in 0..bytes.size - contentLength)
        if (kind == 9) return variableStrings(start, items)
        if (netcdf4 && rank == 2 && width == 1) return textRows(List(dimensions[0]) {
            strictUtf8(bytes, start + it * dimensions[1], dimensions[1])
        })
        if (netcdf4 && rank == 1 && width == 1) return textRows(listOf(strictUtf8(bytes, start, items)))
        return textRows(List(items) { i ->
            val pos = start + i * width
            val count = if (padding and 0xf == 0) {
                var stop = pos
                while (stop < pos + width && bytes[stop] != 0.toByte()) stop++
                stop - pos
            } else width
            strictUtf8(bytes, pos, count).trimEnd('\u0000')
        })
    }
}
