package com.devstdio.plist.model

import java.math.BigInteger
import java.time.Instant

/** Pure in-memory model of a property list. No IDE dependencies. */
sealed interface PlistValue {
    val typeName: String
}

data class PlistString(val value: String) : PlistValue {
    override val typeName get() = "String"
}

data class PlistInteger(val value: BigInteger) : PlistValue {
    constructor(value: Long) : this(BigInteger.valueOf(value))

    override val typeName get() = "Number"
}

data class PlistReal(val value: Double) : PlistValue {
    override val typeName get() = "Real"
}

data class PlistBool(val value: Boolean) : PlistValue {
    override val typeName get() = "Boolean"
}

data class PlistDate(val value: Instant) : PlistValue {
    override val typeName get() = "Date"
}

class PlistData(val bytes: ByteArray) : PlistValue {
    override val typeName get() = "Data"
    override fun equals(other: Any?) = other is PlistData && bytes.contentEquals(other.bytes)
    override fun hashCode() = bytes.contentHashCode()
    override fun toString() = "PlistData(${bytes.size} bytes)"
}

/** Binary-plist only (keyed archives). */
data class PlistUid(val value: Long) : PlistValue {
    override val typeName get() = "UID"
}

data class PlistArray(val items: List<PlistValue>) : PlistValue {
    override val typeName get() = "Array"
}

/** Insertion-ordered dictionary. Duplicate keys are preserved so tools can report them. */
data class PlistDict(val entries: List<Pair<String, PlistValue>>) : PlistValue {
    override val typeName get() = "Dictionary"

    operator fun get(key: String): PlistValue? = entries.firstOrNull { it.first == key }?.second
}

class PlistFormatException(message: String, cause: Throwable? = null) : Exception(message, cause)
