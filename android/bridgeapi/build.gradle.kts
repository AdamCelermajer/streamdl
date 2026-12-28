// The Rust bridge's Kotlin API, one set of types for Android and iOS (docs/IOS_DESIGN.md 2.3).
//
// UniFFI generates one JVM file (JNA) for the bridge. `splitUniffiBindings` cuts it in three:
//   src/commonMain/.../bridge/stremio_bridge_types.kt     the declarations: records, enums, errors,
//                                                          BridgeInterface, EventListener (plain Kotlin)
//   src/androidMain/.../bridge/stremio_bridge.kt          the JNA code, as generated (Android)
//   ../corebridge/src/nativeMain/.../stremio_bridge_native.kt
//                                                          the same FfiConverters and Bridge class over
//                                                          cinterop (iOS, linuxX64), with a typed
//                                                          `UniffiLib` built from UniFFI's C header
// The three outputs are committed, like the generated file was. :app regenerates them on every
// build that builds Rust (generateUniffiBindings, then this task).
//
// This module has no cinterop, so modules that depend on it (:shared) still compile for iOS on
// Windows and Linux (Kotlin's klib cross-compilation skips projects with cinterops).
plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("com.android.kotlin.multiplatform.library")
}

kotlin {
    android {
        namespace = "dev.streamdl.bridgeapi"
        compileSdk { version = release(37) { minorApiLevel = 2 } }
        minSdk = 26
    }
    iosArm64()
    iosSimulatorArm64()
    linuxX64()

    sourceSets {
        androidMain.dependencies {
            // UniFFI's Kotlin bindings call the Rust library through JNA.
            implementation("net.java.dev.jna:jna:5.19.1@aar")
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
        }
    }
}

// ---------------------------------------------------------------------------------------------
// The splitter. Input: UniFFI's JVM file (-PuniffiKotlin=<path>, default: where :app's
// generateUniffiBindings writes it) and the committed C header of :corebridge.
// ---------------------------------------------------------------------------------------------

val bindingsPackageDir = "dev/streamdl/app/bridge"
val commonOut = layout.projectDirectory.file("src/commonMain/kotlin/$bindingsPackageDir/stremio_bridge_types.kt").asFile
val androidOut = layout.projectDirectory.file("src/androidMain/kotlin/$bindingsPackageDir/stremio_bridge.kt").asFile
val nativeOut = rootProject.layout.projectDirectory.file("corebridge/src/nativeMain/kotlin/$bindingsPackageDir/stremio_bridge_native.kt").asFile
val cHeader = rootProject.layout.projectDirectory.file("corebridge/src/nativeInterop/cinterop/stremio_bridgeFFI.h").asFile
val uniffiKotlin = providers.gradleProperty("uniffiKotlin").map { File(it) }
    .orElse(rootProject.layout.projectDirectory.file("app/build/generated/uniffi/$bindingsPackageDir/stremio_bridge.kt").asFile)

// (An object: Gradle can keep a task that calls it in its configuration cache.)
object Splitter {

/** One top-level declaration of the generated file, with the comments and annotations above it. */
data class Decl(val text: String) {
    /** The first line that is not a comment, an annotation or blank. */
    val head: String = text.lines().map { it.trim() }.firstOrNull {
        it.isNotEmpty() && !it.startsWith("//") && !it.startsWith("/*") && !it.startsWith("*") && !it.startsWith("@")
    } ?: ""
}

/** Brace and parenthesis depth change of one line, outside strings and comments. */
fun depthDelta(line: String, inBlock: BooleanArray): Int {
    var d = 0
    var i = 0
    var inString = false
    while (i < line.length) {
        val c = line[i]
        val next = if (i + 1 < line.length) line[i + 1] else ' '
        when {
            inBlock[0] -> if (c == '*' && next == '/') { inBlock[0] = false; i++ }
            inString -> when (c) {
                '\\' -> i++
                '"' -> inString = false
            }
            c == '/' && next == '/' -> return d
            c == '/' && next == '*' -> { inBlock[0] = true; i++ }
            c == '"' -> inString = true
            c == '\'' -> i += if (next == '\\') 3 else 2
            c == '{' || c == '(' -> d++
            c == '}' || c == ')' -> d--
        }
        i++
    }
    return d
}

/** The package/import header and the top-level declarations, in order. */
fun splitDecls(text: String): Pair<String, List<Decl>> {
    val lines = text.lines()
    val firstDecl = lines.indexOfFirst { it.startsWith("// This is a helper for safely working with byte buffers") }
    check(firstDecl > 0) { "UniFFI's file layout changed: no RustBuffer helper comment" }
    val header = lines.subList(0, firstDecl).joinToString("\n")
    val decls = mutableListOf<Decl>()
    val cur = StringBuilder()
    var depth = 0
    val inBlock = booleanArrayOf(false)
    var hasCode = false
    fun flush() {
        if (cur.isNotBlank()) decls += Decl(cur.toString().trimEnd('\n'))
        cur.clear()
        hasCode = false
    }
    for (idx in firstDecl until lines.size) {
        val line = lines[idx]
        val trimmed = line.trim()
        val startsAtColumn0 = line.isNotEmpty() && !line[0].isWhitespace()
        val isCommentOrAnnotation = inBlock[0] || trimmed.startsWith("//") || trimmed.startsWith("/*") ||
            trimmed.startsWith("*") || trimmed.startsWith("@")
        // A new declaration (or its leading comment) starts at column 0 once the last one is closed.
        if (depth == 0 && hasCode && startsAtColumn0 && trimmed != ")" && !trimmed.startsWith("}") && !trimmed.startsWith(")") && !trimmed.startsWith("{")) flush()
        cur.append(line).append('\n')
        if (!isCommentOrAnnotation && trimmed.isNotEmpty()) hasCode = true
        depth += depthDelta(line, inBlock)
        check(depth >= 0) { "unbalanced braces at line ${idx + 1}" }
    }
    check(depth == 0) { "unbalanced braces at the end of the file" }
    flush()
    return header to decls
}

val commonHead = Regex("""^(data class|enum class|sealed class|interface Disposable|inline fun <T : Disposable\?|object UniffiWithHandle|object NoHandle|public interface (?!FfiConverter)\w+)""")
val errorHandlerRe = Regex("""\n\s*companion object ErrorHandler : UniffiRustCallStatusErrorHandler<(\w+)> \{\n(.*?)\n    \}\n""", RegexOption.DOT_MATCHES_ALL)

fun isCommon(d: Decl) = commonHead.containsMatchIn(d.head)

/** The C functions of the header: name -> (return type, parameter types). */
fun parseHeader(h: String): Map<String, Pair<String, List<String>>> {
    val re = Regex("""(?m)^(?:const )?([A-Za-z_][\w ]*?\**)\s+((?:uniffi|ffi)_\w+)\(([^)]*)\);""")
    return re.findAll(h).associate { m ->
        val params = m.groupValues[3].replace("\n", " ").split(",").map { it.trim() }.filter { it.isNotEmpty() && it != "void" }
        m.groupValues[2] to (m.groupValues[1].trim() to params.map { p -> p.substringBeforeLast(' ').trim() })
    }
}

/** Kotlin/Native argument expression for a JVM-typed argument `name` of C type `cType`. */
fun nativeArg(name: String, cType: String): String = when {
    cType == "uint64_t" -> "$name.toULong()"
    cType == "uint32_t" -> "$name.toUInt()"
    cType == "uint16_t" -> "$name.toUShort()"
    cType == "uint8_t" -> "$name.toUByte()"
    else -> name
}

fun jvmParamType(cType: String): String = when {
    cType == "uint64_t" || cType == "int64_t" -> "Long"
    cType == "uint32_t" || cType == "int32_t" -> "Int"
    cType == "uint16_t" || cType == "int16_t" -> "Short"
    cType == "uint8_t" || cType == "int8_t" -> "Byte"
    cType == "float" -> "Float"
    cType == "double" -> "Double"
    cType == "RustBuffer" -> "RustBufferByValue"
    cType == "ForeignBytes" -> "kotlinx.cinterop.CValue<ForeignBytes>"
    cType.startsWith("RustCallStatus") -> "UniffiStatus"
    cType.startsWith("UniffiRustFutureContinuationCallback") -> "UniffiRustFutureContinuationCallback"
    else -> error("no Kotlin type for C type '$cType'")
}

/** Return type and conversion of the C result to the JVM bindings' type. */
fun jvmReturn(cType: String): Pair<String, String> = when (cType) {
    "void" -> "Unit" to ""
    "uint64_t" -> "Long" to ".toLong()"
    "int64_t" -> "Long" to ""
    "uint32_t", "uint16_t" -> "Int" to ".toInt()"
    "int32_t" -> "Int" to ""
    "int16_t" -> "Short" to ""
    "int8_t" -> "Byte" to ""
    "uint8_t" -> "Byte" to ".toByte()"
    "float" -> "Float" to ""
    "double" -> "Double" to ""
    "RustBuffer" -> "RustBufferByValue" to ""
    else -> error("no Kotlin return type for C type '$cType'")
}

/** The names of the external functions declared in the JVM object `obj` (e.g. UniffiLib). */
fun externalFuns(d: Decl): List<String> = Regex("""external fun (\w+)\(""").findAll(d.text).map { it.groupValues[1] }.toList()

fun nativeWrapper(name: String, header: Map<String, Pair<String, List<String>>>): String {
    val (ret, params) = header[name] ?: error("$name is in the JVM bindings but not in the C header: regenerate the header")
    val names = params.indices.map { "p$it" }
    val sig = params.mapIndexed { i, t -> "${names[i]}: ${jvmParamType(t)}" }.joinToString(", ")
    val args = params.mapIndexed { i, t -> nativeArg(names[i], t) }.joinToString(", ")
    val (kret, conv) = jvmReturn(ret)
    return "    fun $name($sig): $kret = dev.streamdl.corebridge.ffi.$name($args)$conv"
}

/** Edits that make JVM code of the generated file compile for Kotlin/Native over the runtime. */
fun toNative(s: String): String = s
    .replace("RustBuffer.ByValue", "RustBufferByValue")
    .replace(Regex("""(?m)^\s*@Synchronized\s*\n"""), "")
    // Kotlin/Native checks @Throws against the interface (it matters only for Objective-C export).
    .replace(Regex("""(?m)^(\s*)@Throws\(\w+::class\)\s*"""), "$1")
    .replace(Regex("""(?m)^\s*java\.lang\.ref\.Reference\.reachabilityFence\(this\)\s*\n"""), "")
    .replace("this.javaClass.simpleName", "this::class.simpleName")

fun renameErrorHandlers(s: String, errorTypes: List<String>): String {
    var out = s
    for (e in errorTypes) {
        out = out.replace("$e.ErrorHandler", "${e}ErrorHandler").replace("uniffiRustCallWithError($e)", "uniffiRustCallWithError(${e}ErrorHandler)")
    }
    return out
}

/** Android 8 does not have it: KeepReachable.kt. */
val FENCE = "java.lang.ref.Reference.reachabilityFence("

val generatedNote = """
    |// Generated by :bridgeapi:splitUniffiBindings from UniFFI's Kotlin bindings (android/bridgeapi/build.gradle.kts).
    |// Do not edit: regenerate (any :app build that builds Rust, or the task with -PuniffiKotlin=<file>).
""".trimMargin()

fun splitBindings(source: String, headerText: String): Triple<String, String, String> {
    val (header, decls0) = splitDecls(source.replace("\r\n", "\n"))
    // Error types: their `companion object ErrorHandler` uses RustBuffer, so it leaves the class.
    val errorTypes = mutableListOf<String>()
    val decls = mutableListOf<Decl>()
    val handlers = mutableMapOf<String, String>()
    for (d in decls0) {
        val m = errorHandlerRe.find(d.text)
        if (m != null) {
            val type = m.groupValues[1]
            errorTypes += type
            decls += Decl(d.text.replaceRange(m.range, "\n    companion object\n"))
            handlers[type] = "internal object ${type}ErrorHandler : UniffiRustCallStatusErrorHandler<$type> {\n${m.groupValues[2]}\n}"
        } else {
            decls += d
        }
    }
    check(errorTypes.isNotEmpty()) { "UniFFI's file layout changed: no error type with a companion ErrorHandler" }

    val pkg = header.lines().first { it.startsWith("package ") }
    val common = buildString {
        append(generatedNote).append("\n// The declarations of the bridge API: the same on Android and iOS.\n\n")
        append("@file:Suppress(\"NAME_SHADOWING\")\n\n").append(pkg).append("\n\n")
        for (d in decls.filter(::isCommon)) append(d.text).append("\n\n")
    }
    val android = buildString {
        append(generatedNote).append("\n// The JNA part of the bindings (Android); the declarations are in commonMain.\n\n")
        append(header.trimEnd()).append("\n\n")
        for (d in decls.filterNot(::isCommon)) append(renameErrorHandlers(d.text, errorTypes).replace(FENCE, "keepReachable(")).append("\n\n")
        for (h in handlers.values) append(h).append("\n\n")
    }

    val cFuns = parseHeader(headerText)
    val byHead = { prefix: String -> decls.first { it.head.startsWith(prefix) } }
    val libFuns = externalFuns(byHead("internal object UniffiLib"))
    val checkFuns = externalFuns(byHead("internal object IntegrityCheckingUniffiLib"))
    val uniffiLibInit = Regex("""(?m)^\s*(uniffiCallbackInterface\w+)\.register\(this\)""").findAll(byHead("internal object UniffiLib").text)
        .map { it.groupValues[1] }.toList()
    val copyNative = Regex("""^(public object FfiConverter(Type|Optional|Sequence|Map)\w*|open class \w+: Disposable|private fun uniffiCheck(ContractApiVersion|ApiChecksums))""")
    val native = buildString {
        append(generatedNote).append("\n// The bindings over cinterop (Kotlin/Native): the JVM file's FfiConverters and objects, on the\n")
        append("// runtime of UniffiRuntime.kt, with a typed UniffiLib over UniFFI's C header.\n\n")
        append("@file:Suppress(\"NAME_SHADOWING\", \"UNUSED_PARAMETER\", \"RemoveRedundantQualifierName\")\n")
        append("@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)\n\n").append(pkg).append("\n\n")
        append("import dev.streamdl.corebridge.ffi.ForeignBytes\n")
        append("import dev.streamdl.corebridge.ffi.UniffiRustFutureContinuationCallback\n\n")
        append("internal object IntegrityCheckingUniffiLib {\n    init {\n        uniffiCheckContractApiVersion(this)\n        uniffiCheckApiChecksums(this)\n    }\n\n")
        append("    internal fun ensureInitialized() = Unit\n")
        for (f in checkFuns) append(nativeWrapper(f, cFuns)).append('\n')
        append("}\n\n")
        append("internal object UniffiLib {\n    internal val CLEANER: UniffiCleaner = UniffiCleaner.create()\n\n    init {\n")
        append("        IntegrityCheckingUniffiLib.ensureInitialized()\n")
        for (cb in uniffiLibInit) append("        $cb.register(this)\n")
        append("    }\n\n    internal fun ensureInitialized() = Unit\n")
        // The callback vtables are registered by the C trampolines of stremio_bridge.def.
        for (f in libFuns.filterNot { it.contains("_init_callback_vtable_") }) append(nativeWrapper(f, cFuns)).append('\n')
        append("}\n\n")
        append("public fun uniffiEnsureInitialized() {\n    UniffiLib.ensureInitialized()\n}\n\n")
        for (d in decls.filter { copyNative.containsMatchIn(it.head) }) {
            append(toNative(renameErrorHandlers(d.text, errorTypes))).append("\n\n")
        }
        for (h in handlers.values) append(toNative(h)).append("\n\n")
    }
    return Triple(common, android, native)
}

}

// A release build changes no source file: it fails when the committed ones are not up to date.
val compare = gradle.startParameter.taskNames.any { it.contains("release", ignoreCase = true) }

val splitUniffiBindings = tasks.register("splitUniffiBindings") {
    group = "rust"
    description = "Splits UniFFI's Kotlin bindings into commonMain types, Android JNA code and Kotlin/Native code"
    val input = uniffiKotlin
    val headerFile = cHeader
    val outs = listOf(commonOut, androidOut, nativeOut)
    inputs.file(input)
    inputs.file(headerFile)
    // (A release build only reads them.)
    val onlyCompare = compare
    if (!onlyCompare) outputs.files(outs)
    doLast {
        val (common, android, native) = Splitter.splitBindings(input.get().readText(), headerFile.readText())
        for ((file, text) in outs.zip(listOf(common, android, native))) {
            if (file.exists() && file.readText() == text) continue
            if (onlyCompare) throw GradleException("${file.name} is not that of this Rust library: run assembleDebug, and commit what it changes")
            file.parentFile.mkdirs()
            file.writeText(text)
        }
    }
}

// When both run, the split comes first (the sources are files in src/). A release build compiles them meanwhile.
if (!compare) tasks.matching { it.name.startsWith("compile") }.configureEach { mustRunAfter(splitUniffiBindings) }
