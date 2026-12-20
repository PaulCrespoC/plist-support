package com.devstdio.plist.model

enum class PlistFormat { XML, BINARY }

object PlistCodec {
    fun detect(bytes: ByteArray): PlistFormat =
        if (BinaryPlistCodec.isBinary(bytes)) PlistFormat.BINARY else PlistFormat.XML

    fun decode(bytes: ByteArray): PlistValue = when (detect(bytes)) {
        PlistFormat.BINARY -> BinaryPlistCodec.decode(bytes)
        PlistFormat.XML -> XmlPlistCodec.decode(bytes)
    }

    /** XML plists spell a UID as `{CF$UID: n}`; turn those back into [PlistUid] before writing a binary plist. */
    fun restoreUids(v: PlistValue): PlistValue = when (v) {
        is PlistDict -> {
            val only = v.entries.singleOrNull()
            val n = (only?.second as? PlistInteger)?.value
            if (only != null && only.first == "CF\$UID" && n != null && n.signum() >= 0 && n.bitLength() <= 63) {
                PlistUid(n.toLong())
            } else {
                PlistDict(v.entries.map { it.first to restoreUids(it.second) })
            }
        }
        is PlistArray -> PlistArray(v.items.map(::restoreUids))
        else -> v
    }
}
