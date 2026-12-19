package me.purainity.miuithemeextension.dex

import java.io.File
import java.util.zip.ZipFile

/**
 * 纯 Kotlin 只读 DEX 解析器（8.4）：
 * 解析 string / type / proto / field / method / class 表，将每个方法字节码中的
 * const-string / const-string/jumbo 指令引用的字符串常量关联回所属方法，用于按特征定位混淆目标。
 */
class DexIndex(private val bytes: ByteArray) {
    /** 单个方法的只读索引记录：所属类描述符、方法名、参数与返回类型、访问标志及方法体字符串集合 */
    data class MethodRef(
        val owner: String,
        val name: String,
        val parameters: List<String>,
        val returns: String,
        val access: Int,
        val strings: Set<String>,
    ) {
        val isStatic: Boolean get() = (access and 0x8) != 0
    }

    private fun checkRange(offset: Int, size: Int) {
        require(offset >= 0 && size >= 0 && offset.toLong() + size <= bytes.size) { "DEX bounds" }
    }

    private fun u1(offset: Int): Int {
        checkRange(offset, 1)
        return bytes[offset].toInt() and 0xFF
    }

    private fun u2(offset: Int): Int = u1(offset) or (u1(offset + 1) shl 8)

    private fun u4(offset: Int): Int {
        checkRange(offset, 4)
        val value = u2(offset).toLong() or (u2(offset + 2).toLong() shl 16)
        require(value <= Int.MAX_VALUE) { "DEX integer overflow" }
        return value.toInt()
    }

    /** 顺序游标，用于逐字节解码 ULEB128 变长无符号整数 */
    private inner class Cursor(var offset: Int) {
        fun uleb128(): Int {
            var result = 0L
            for (shift in 0..28 step 7) {
                val byte = u1(offset++)
                result = result or ((byte and 0x7F).toLong() shl shift)
                if ((byte and 0x80) == 0) {
                    require(result <= Int.MAX_VALUE)
                    return result.toInt()
                }
            }
            error("Invalid ULEB128")
        }
    }

    /** 解析 DEX 并返回类描述符以 [classPrefix] 开头的全部已实现方法 */
    fun methods(classPrefix: String): List<MethodRef> {
        checkRange(0, HEADER_SIZE)
        // 校验魔数 "dex\n"、字节序标记、头大小与文件总长
        require(bytes.copyOfRange(0, 4).contentEquals(DEX_MAGIC)) { "Not DEX" }
        require(u4(40) == ENDIAN_CONSTANT && u4(36) == HEADER_SIZE && u4(32) == bytes.size) {
            "Unsupported DEX header"
        }

        fun table(countOffset: Int, entryWidth: Int): Pair<Int, Int> {
            val count = u4(countOffset)
            val offset = u4(countOffset + 4)
            require(count <= bytes.size / entryWidth)
            checkRange(offset, count * entryWidth)
            return count to offset
        }

        val (stringCount, stringOffset) = table(56, 4)
        val strings = Array(stringCount) { index -> decodeMutf8(u4(stringOffset + index * 4)) }

        val (typeCount, typeOffset) = table(64, 4)
        val types = Array(typeCount) { index -> strings[u4(typeOffset + index * 4)] }

        val (protoCount, protoOffset) = table(72, 12)
        val (fieldCount, _) = table(80, 8)
        val (methodCount, methodOffset) = table(88, 8)
        val (classCount, classOffset) = table(96, 32)

        val result = ArrayList<MethodRef>()
        for (i in 0 until classCount) {
            val classDef = classOffset + i * 32
            val owner = types[u4(classDef)]
            if (!owner.startsWith(classPrefix)) continue
            val classDataOffset = u4(classDef + 24)
            if (classDataOffset == 0) continue

            val cursor = Cursor(classDataOffset)
            val staticFields = cursor.uleb128()
            val instanceFields = cursor.uleb128()
            val directMethods = cursor.uleb128()
            val virtualMethods = cursor.uleb128()
            require(staticFields.toLong() + instanceFields <= fieldCount)
            require(directMethods.toLong() + virtualMethods <= methodCount)

            // 跳过静态与实例字段区（每项含 field_idx_diff 与 access_flags）
            repeat(staticFields + instanceFields) {
                cursor.uleb128()
                cursor.uleb128()
            }

            // 直接方法与虚方法各自从 0 开始差分编码 method_idx
            for (count in intArrayOf(directMethods, virtualMethods)) {
                var methodIndex = 0
                repeat(count) {
                    val delta = cursor.uleb128()
                    require(delta.toLong() + methodIndex < methodCount)
                    methodIndex += delta
                    val access = cursor.uleb128()
                    val codeOffset = cursor.uleb128()
                    if (codeOffset != 0) {
                        val methodId = methodOffset + methodIndex * 8
                        require(types[u2(methodId)] == owner)
                        val protoIndex = u2(methodId + 2)
                        require(protoIndex < protoCount)
                        val proto = protoOffset + protoIndex * 12
                        val paramsOffset = u4(proto + 8)
                        val params = if (paramsOffset == 0) {
                            emptyList()
                        } else {
                            val size = u4(paramsOffset)
                            require(size <= bytes.size / 2)
                            checkRange(paramsOffset + 4, size * 2)
                            List(size) { idx -> types[u2(paramsOffset + 4 + idx * 2)] }
                        }
                        result += MethodRef(
                            owner = owner,
                            name = strings[u4(methodId + 4)],
                            parameters = params,
                            returns = types[u4(proto + 4)],
                            access = access,
                            strings = extractCodeStrings(codeOffset, strings),
                        )
                    }
                }
            }
        }
        return result
    }

    /** 按 DEX Modified UTF-8 规则解码单个字符串池条目 */
    private fun decodeMutf8(offset: Int): String {
        val cursor = Cursor(offset)
        val utf16Length = cursor.uleb128()
        require(utf16Length <= bytes.size)
        val builder = StringBuilder(utf16Length)
        while (true) {
            val first = u1(cursor.offset++)
            if (first == 0) break
            builder.append(
                when {
                    (first and 0x80) == 0 -> first.toChar()
                    (first and 0xE0) == 0xC0 -> {
                        val second = u1(cursor.offset++)
                        require((second and 0xC0) == 0x80)
                        (((first and 0x1F) shl 6) or (second and 0x3F)).toChar()
                    }
                    (first and 0xF0) == 0xE0 -> {
                        val second = u1(cursor.offset++)
                        val third = u1(cursor.offset++)
                        require((second and 0xC0) == 0x80 && (third and 0xC0) == 0x80)
                        (((first and 0x0F) shl 12) or ((second and 0x3F) shl 6) or (third and 0x3F)).toChar()
                    }
                    else -> error("Invalid modified UTF-8")
                },
            )
            require(builder.length <= utf16Length)
        }
        require(builder.length == utf16Length)
        return builder.toString()
    }

    /** 扫描方法字节码，收集 const-string（0x1a）与 const-string/jumbo（0x1b）引用的字符串 */
    private fun extractCodeStrings(codeOffset: Int, strings: Array<String>): Set<String> {
        checkRange(codeOffset, 16)
        val units = u4(codeOffset + 12)
        require(units <= bytes.size / 2)
        val start = codeOffset + 16
        checkRange(start, units * 2)

        fun word(relative: Int): Int {
            require(relative in 0 until units)
            return u2(start + relative * 2)
        }

        fun wide(relative: Int): Int {
            require(relative >= 0 && relative + 1 < units)
            return u4(start + relative * 2)
        }

        var cursor = 0
        val found = HashSet<String>()
        while (cursor < units) {
            val insn = word(cursor)
            val opcode = insn and 0xFF
            if (opcode == 0x1A) found += strings[word(cursor + 1)]
            if (opcode == 0x1B) found += strings[wide(cursor + 1)]

            // 跳过 switch / fill-array-data 伪指令 payload，普通指令查操作码宽度表
            val width = if (opcode == 0 && insn != 0) {
                when (insn) {
                    0x0100 -> 4L + word(cursor + 1) * 2L
                    0x0200 -> 2L + word(cursor + 1) * 4L
                    0x0300 -> 4L + (word(cursor + 1).toLong() * wide(cursor + 2) + 1L) / 2L
                    else -> error("Unknown DEX payload: $insn")
                }
            } else {
                instructionWidth(opcode).toLong()
            }
            require(width > 0 && cursor.toLong() + width <= units) { "DEX instruction bounds" }
            cursor += width.toInt()
        }
        return found
    }

    /** Dalvik 指令宽度表（单位：16 位代码单元） */
    private fun instructionWidth(opcode: Int): Int = when (opcode) {
        0x00, 0x01, 0x04, 0x07, in 0x0A..0x12, 0x1D, 0x1E, 0x21, 0x27, 0x28, in 0x7B..0x8F, in 0xB0..0xCF -> 1
        0x02, 0x05, 0x08, 0x13, 0x15, 0x16, 0x19, 0x1A, 0x1C, 0x1F, 0x20, 0x22, 0x23, 0x29,
        in 0x2D..0x3D, in 0x44..0x6D, in 0x90..0xAF, in 0xD0..0xE2, 0xFE, 0xFF -> 2
        0x03, 0x06, 0x09, 0x14, 0x17, 0x1B, in 0x24..0x26, in 0x2A..0x2C, in 0x6E..0x72, in 0x74..0x78, 0xFC, 0xFD -> 3
        0xFA, 0xFB -> 4
        0x18 -> 5
        else -> error("Unsupported DEX opcode: $opcode")
    }

    companion object {
        private const val HEADER_SIZE = 112
        private const val ENDIAN_CONSTANT = 0x12345678
        private const val MAX_DEX_BYTES = 96L * 1024 * 1024
        private val DEX_MAGIC = byteArrayOf(100, 101, 120, 10)
        private val DEX_ENTRY_PATTERN = Regex("classes[0-9]*\\.dex")

        /** 扫描 APK（含 split）内所有 classes*.dex，单个 dex 解析异常通过回调隔离跳过 */
        fun scanApk(
            apkFile: File,
            classPrefix: String,
            onError: (String, Exception) -> Unit = { _, error -> throw error },
        ): List<MethodRef> = ZipFile(apkFile).use { zip ->
            zip.entries().asSequence()
                .filter { DEX_ENTRY_PATTERN.matches(it.name) }
                .flatMap { entry ->
                    try {
                        require(entry.size in HEADER_SIZE..MAX_DEX_BYTES)
                        val data = zip.getInputStream(entry).use { it.readBytes() }
                        require(data.size.toLong() == entry.size)
                        DexIndex(data).methods(classPrefix).asSequence()
                    } catch (error: Exception) {
                        onError(entry.name, error)
                        emptySequence()
                    }
                }
                .toList()
        }
    }
}
