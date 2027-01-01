package app.morphe.patches.mapsautomotive

import app.morphe.patcher.extensions.InstructionExtensions.addInstruction
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.replaceInstruction
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.OffsetInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.RegisterRangeInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.TypeReference
import java.util.logging.Logger

// Fork addition: offline maps that stay at 0%. The cause on the Omoda: Google refuses the request for an area's files
// when it names no country (HTTP 400, INVALID_ARGUMENT), and a head unit without a SIM, with a language without a region,
// gives Maps none. Where Maps finds none, the country of the car's time zone goes in (OfflineDownloads.country); that has
// no switch and nothing else changes. The switches are for finding other causes and start off. What it finds, in 26.03.020003.E:
// - One class (qjr, by "Failed to persist LegalInformation.") answers which country applies: a static method (qjr.g) for
//   the stored one, or the language's region without one, and one without parameters (qjr.f) that waits for it a moment.
// - The downloader of offline files asks Maps' offline store for the next one and hands the results back (omr.a and
//   omr.c, by the names of the store's calls in their error messages). One method of the store (orr.g) logs all its errors,
//   and one without parameters (orr.j) tells whether Maps has marked the store as damaged.
// - Before that, Maps asks Google which files an area needs (osv.f, by "prepareUpdate"). A failed request ends in an exception
//   that names the error (oso). The answer, good or bad, goes to the store, which judges it (psr.a): both are messages of
//   bytes, the first two that method gets. In the one that asks, the second is the request as the store prepared it.
// - Its HTTP engine (rov) gets a CronetEngine and an Executor, and makes one request per try with its own callback (ror).
// - The request it is given (rpj) prints as "DownloadRequest{uri=".
// - The end of a download (ory: onFailure and onSuccess of Guava's FutureCallback) calls omr.c.
// - The Java engine inside Maps opens its connection in one place (aoeq), into the HttpURLConnection field of its request.
// - Every request to Google gets its headers from one class (qmq, made per request), which looks up their names in another (qni,
//   by their texts). It names the app's certificate and package; for the request for the list these can be Google's own.
// Every find must be the only one. In a Maps version where one is not, this patch does nothing and says so.

private const val OFFLINE_DOWNLOADS = "Lapp/morphe/extension/mapsautomotive/patches/OfflineDownloads;"
private const val MORPHE_EXTENSION = "Lapp/morphe/extension/"
private const val CRONET_ENGINE = "Lorg/chromium/net/CronetEngine;"
private const val CRONET_CALLBACK = "Lorg/chromium/net/UrlRequest\$Callback;"
private const val CRONET_REQUEST = "Lorg/chromium/net/UrlRequest;"
private const val CRONET_RESPONSE = "Lorg/chromium/net/UrlResponseInfo;"
private const val CRONET_ERROR = "Lorg/chromium/net/CronetException;"
private const val CRONET_JAVA_REQUEST = "Lorg/chromium/net/ExperimentalUrlRequest;"
private const val HTTP_CONNECTION = "Ljava/net/HttpURLConnection;"
private const val NEXT_DOWNLOAD = "getNextDownload"
private const val DOWNLOAD_RESULT = "setDownloadResult"
private const val LIST_REQUEST = "prepareUpdate"
private const val LIST_ANSWER = "assessOfflineUpdateResponse"
private const val NO_ACCOUNT = "Owner{account_id=redacted,user_id="
private const val CERTIFICATE_HEADER = "X-Android-Cert"
private const val PACKAGE_HEADER = "X-Android-Package"
private const val LISTENABLE_FUTURE = "Lcom/google/common/util/concurrent/ListenableFuture;"
private const val BYTES = "[B"
private const val AN_EXCEPTION = "Ljava/lang/Exception;"
private const val A_RUNTIME_EXCEPTION = "Ljava/lang/RuntimeException;"
private const val INCOGNITO = "Tried to downloadOneFile while in Incognito mode!"
private const val DOWNLOAD_REQUEST = "DownloadRequest{uri="
private const val A_STRING = "Ljava/lang/String;"
private const val LEGAL_COUNTRY = "Failed to persist LegalInformation."
private const val A_LOCALE = "Ljava/util/Locale;"
private const val AN_OBJECT = "Ljava/lang/Object;"
private const val A_THROWABLE = "Ljava/lang/Throwable;"
private const val A_URI = "Ljava/net/URI;"
private const val A_URL = "Ljava/net/URL;"
private const val A_CONNECTION = "Ljava/net/URLConnection;"
private const val AN_EXECUTOR = "Ljava/util/concurrent/Executor;"
private val offlineLogger = Logger.getLogger("app.morphe.patches.mapsautomotive.OfflineDownloadsPatch")

@Suppress("unused")
val offlineDownloadsPatch = bytecodePatch(
    name = "Offline map downloads",
    description = "For offline maps that stay at 0%. When Maps finds no country (no SIM, a language without a region), " +
        "it gets the one of the car's time zone. Adds to Report Maps, all off at first: ask Google for the files as the " +
        "original Maps, download with Maps' own engine instead of MicroG-RE's, and keep a short log of what happens.",
    default = true,
) {
    compatibleWith(compatibility)
    dependsOn(automotiveMicroGPatch)

    execute {
        for ((name, parameters, returnType) in OFFLINE_HOOKS) requireExtensionMethod(OFFLINE_DOWNLOADS, name, parameters, returnType)

        // Everything is found before anything is changed.
        val classes = mutableListOf<ClassDef>()
        classDefForEach { if (!it.type.startsWith(MORPHE_EXTENSION)) classes += it }
        // The country first and by itself: it is the fix, the rest only helps to find other causes.
        try {
            val answers = classes.findCountry()
            for (answer in answers) mutableMethodOf(answer).let { method ->
                val at = method.offlineCode().indexOfFirst { it.opcode == Opcode.RETURN_OBJECT }
                val register = (method.offlineCode()[at] as OneRegisterInstruction).registerA
                // In place of the return, which jumps may lead to, so they lead to the call.
                method.replaceInstruction(at, "invoke-static/range { v$register .. v$register }, $OFFLINE_DOWNLOADS->country($A_STRING)$A_STRING")
                method.addInstructions(
                    at + 1,
                    """
                        move-result-object v$register
                        return-object v$register
                    """.trimIndent(),
                )
            }
            offlineLogger.info("Offline downloads: country ${answers.joinToString()}")
        } catch (error: Exception) {
            offlineLogger.warning("${error.message}. Without a country from the SIM or the language, offline maps will not download")
        }
        val found = try {
            classes.findOfflineDownloads()
        } catch (error: Exception) {
            // A Maps version this was not written for: no switches, and the rest of the patches still apply.
            offlineLogger.warning("${error.message}. This Maps version gets no offline download switches")
            return@execute
        }
        found.run {
            // The engine: the constructor's first parameter, after the superclass's constructor.
            mutableMethodOf(engine).let { method ->
                method.addInstructions(
                    method.afterSuper(),
                    """
                        invoke-static/range { p1 .. p1 }, $OFFLINE_DOWNLOADS->engine($AN_OBJECT)$AN_OBJECT
                        move-result-object p1
                        check-cast p1, $CRONET_ENGINE
                    """.trimIndent(),
                )
            }
            mutableMethodOf(open).let { method ->
                val at = method.implementation!!.instructions.withIndex().filter { it.value.opensUrl() }.map { it.index }
                if (at.size != 1) notOffline("expected one URL.openConnection in $method, found ${at.size}")
                val call = method.implementation!!.instructions[at.single()]
                val from = when (call) {
                    is FiveRegisterInstruction -> call.registerC
                    is RegisterRangeInstruction -> call.startRegister
                    else -> notOffline("unexpected call ${call.opcode}")
                }
                method.replaceInstruction(
                    at.single(), "invoke-static/range { v$from .. v$from }, $OFFLINE_DOWNLOADS->openConnection($A_URL)$A_CONNECTION",
                )
            }

            // The log. Within a method from its end to its start, so the places found stay right.
            mutableMethodOf(next).let { method ->
                val texts = method.implementation!!.instructions.withIndex().mapNotNull { (index, instruction) ->
                    stringReferenceOf(instruction)?.string?.takeIf { it == NEXT_DOWNLOAD || it == INCOGNITO }?.let { index to it }
                }
                if (texts.size != 2) notOffline("expected two messages in $method, found ${texts.size}")
                texts.sortedByDescending { it.first }.forEach { (index, text) ->
                    // Behind the instruction that loads the text, so no jump can pass the hook.
                    if (text == INCOGNITO) method.addInstruction(index + 1, "invoke-static {}, $OFFLINE_DOWNLOADS->incognito()V")
                }
                method.addInstruction(0, "invoke-static {}, $OFFLINE_DOWNLOADS->checked()V")
            }
            mutableMethodOf(result).let { method ->
                method.addInstruction(0, "invoke-static/range { p1 .. p1 }, $OFFLINE_DOWNLOADS->finished($A_STRING)V")
            }
            mutableMethodOf(storeError).addInstruction(0, "invoke-static/range { p1 .. p2 }, $OFFLINE_DOWNLOADS->storeFailed($A_STRING$A_THROWABLE)V")
            mutableMethodOf(storeBroken).let { method ->
                val at = method.offlineCode().indexOfFirst { it.opcode == Opcode.RETURN }
                val answer = (method.offlineCode()[at] as OneRegisterInstruction).registerA
                method.addInstruction(at, "invoke-static/range { v$answer .. v$answer }, $OFFLINE_DOWNLOADS->storeBroken(Z)V")
            }

            // Who asks for the list. In the constructor at its end, where its parameters are not needed any more.
            mutableMethodOf(senderMade).let { method ->
                method.addInstructions(
                    method.offlineCode().lastIndex,
                    """
                        iget-object p2, p0, $senderRequest
                        instance-of p1, p2, $listMessage
                        invoke-static/range { p0 .. p1 }, $OFFLINE_DOWNLOADS->request(${AN_OBJECT}Z)V
                    """.trimIndent(),
                )
            }
            mutableMethodOf(sender).let { method ->
                method.headerValues(headerNames).sortedByDescending { it.at }.forEach { (at, register, header) ->
                    val hook = if (header == CERTIFICATE_HEADER) "certificate" else "packageName"
                    method.addInstructions(
                        at,
                        """
                            invoke-static/range { v$register .. v$register }, $OFFLINE_DOWNLOADS->$hook($A_STRING)$A_STRING
                            move-result-object v$register
                        """.trimIndent(),
                    )
                }
                method.addInstruction(0, "invoke-static/range { p0 .. p0 }, $OFFLINE_DOWNLOADS->sending($AN_OBJECT)V")
            }

            // The list of files.
            mutableMethodOf(listRequest).let { method ->
                val made = method.byteResults().second
                val bytes = (method.offlineCode()[made] as OneRegisterInstruction).registerA
                method.addInstruction(made + 1, "invoke-static/range { v$bytes .. v$bytes }, $OFFLINE_DOWNLOADS->listContents($BYTES)V")
                method.addInstruction(0, "invoke-static {}, $OFFLINE_DOWNLOADS->listAsked()V")
            }
            mutableMethodOf(account).let { method ->
                val at = method.offlineCode().indexOfFirst { stringReferenceOf(it)?.string == NO_ACCOUNT }
                method.addInstruction(at + 1, "invoke-static {}, $OFFLINE_DOWNLOADS->noAccount()V")
            }
            mutableMethodOf(listError).let {
                it.addInstruction(it.afterSuper(), "invoke-static/range { p1 .. p2 }, $OFFLINE_DOWNLOADS->listFailed($AN_OBJECT$A_THROWABLE)V")
            }
            mutableMethodOf(listAnswer).let { method ->
                val (answer, verdict) = method.byteResults()
                for ((index, hook) in listOf(verdict to "listVerdict", answer to "listAnswer")) {
                    val bytes = (method.offlineCode()[index] as OneRegisterInstruction).registerA
                    method.addInstruction(index + 1, "invoke-static/range { v$bytes .. v$bytes }, $OFFLINE_DOWNLOADS->$hook($BYTES)V")
                }
                method.addInstruction(0, "invoke-static/range { p2 .. p3 }, $OFFLINE_DOWNLOADS->listJudged(II)V")
            }

            mutableMethodOf(request0).let {
                it.addInstruction(it.afterSuper(), "invoke-static/range { p1 .. p1 }, $OFFLINE_DOWNLOADS->queued($A_URI)V")
            }
            mutableMethodOf(ask).addInstruction(0, "invoke-static/range { p1 .. p1 }, $OFFLINE_DOWNLOADS->asked($A_STRING)V")
            mutableMethodOf(listener.methods.single { it.name == "<init>" }).let {
                it.addInstruction(it.afterSuper(), "invoke-static/range { p0 .. p0 }, $OFFLINE_DOWNLOADS->listening($AN_OBJECT)V")
            }
            fun heard(name: String, parameters: List<String>, hook: String) {
                val method = listener.methods.singleOrNull { it.name == name && it.takes() == parameters && it.implementation != null }
                    ?: notOffline("the callback has no $name")
                mutableMethodOf(method).addInstruction(
                    0, "invoke-static/range { p0 .. p${parameters.size} }, $OFFLINE_DOWNLOADS->$hook(${AN_OBJECT.repeat(parameters.size + 1)})V",
                )
            }
            heard("onResponseStarted", listOf(CRONET_REQUEST, CRONET_RESPONSE), "answered")
            heard("onSucceeded", listOf(CRONET_REQUEST, CRONET_RESPONSE), "received")
            heard("onFailed", listOf(CRONET_REQUEST, CRONET_RESPONSE, CRONET_ERROR), "broke")
            mutableMethodOf(bad).addInstruction(0, "invoke-static/range { p1 .. p1 }, $OFFLINE_DOWNLOADS->failed($A_THROWABLE)V")
            mutableMethodOf(good).addInstruction(0, "invoke-static {}, $OFFLINE_DOWNLOADS->succeeded()V")

            offlineLogger.info(
                "Offline downloads: queue $next, result $result, HTTP engine ${http.type}, callback ${listener.type}, " +
                    "request ${request.type}, end ${end.type}, own connection $open, store error $storeError, damaged $storeBroken, " +
                    "list $listRequest, its error $listError, answer $listAnswer, account $account, headers $sender for $listMessage",
            )
        }
        IncludedFeatures.features += "offline_engine"
        IncludedFeatures.features += "offline_log"
        IncludedFeatures.features += "offline_as_car"
        IncludedFeatures.features += "offline_as_phone"
    }
}

/** The two methods that answer which country applies, each with one return. */
private fun List<ClassDef>.findCountry(): List<Method> {
    val owner = offlineClass("the country") { type -> type.methods.any { it.hasText(LEGAL_COUNTRY) } }
    val stored = owner.methods.filter { method ->
        AccessFlags.STATIC.isSet(method.accessFlags) && method.returnType == A_STRING && method.takes().size == 1 &&
            method.offlineCode().any { it.offlineCall()?.let { call -> call.definingClass == A_LOCALE && call.name == "getCountry" } == true }
    }.singleOrNull() ?: notOffline("the stored country is not clear in ${owner.type}")
    val waited = owner.methods.filter {
        !AccessFlags.STATIC.isSet(it.accessFlags) && it.returnType == A_STRING && it.takes().isEmpty() && it.implementation != null
    }.singleOrNull() ?: notOffline("the country is not clear in ${owner.type}")
    return listOf(stored, waited).onEach { method ->
        if (method.offlineCode().count { it.opcode == Opcode.RETURN_OBJECT } != 1) notOffline("unexpected $method")
    }
}

private class OfflineCode(
    val next: Method, val result: Method, val http: ClassDef, val engine: Method, val ask: Method, val listener: ClassDef,
    val request: ClassDef, val request0: Method, val end: ClassDef, val bad: Method, val good: Method, val open: Method,
    val storeError: Method, val storeBroken: Method, val listRequest: Method, val listError: Method, val listAnswer: Method, val account: Method,
    val listMessage: String, val sender: Method, val senderMade: Method, val senderRequest: String, val headerNames: Map<String, String>,
)

private fun List<ClassDef>.findOfflineDownloads(): OfflineCode {
    val next = offlineMethod("the file queue") { it.hasText(NEXT_DOWNLOAD) && it.hasText(INCOGNITO) }
    val result = offlineMethod("the file result") {
        it.definingClass == next.definingClass && it.hasText(DOWNLOAD_RESULT) && it.takes().firstOrNull() == A_STRING
    }
    val http = offlineClass("the HTTP engine") { type ->
        type.methods.any { it.name == "<init>" && it.takes() == listOf(CRONET_ENGINE, AN_EXECUTOR) } &&
            type.methods.any { it.asksCronet() && it.takes() == listOf(A_STRING) }
    }
    val engine = http.methods.single { it.name == "<init>" && it.takes() == listOf(CRONET_ENGINE, AN_EXECUTOR) }
    val ask = http.methods.single { it.asksCronet() && it.takes() == listOf(A_STRING) }
    val created = ask.offlineCode().filter { it.opcode == Opcode.NEW_INSTANCE }.map { (it.offlineReference() as TypeReference).type }.toSet()
    val listener = offlineClass("the request's callback") { it.type in created && it.superclass == CRONET_CALLBACK }
    val request = offlineClass("the download request") { type ->
        type.methods.any { it.name == "toString" && it.takes().isEmpty() && it.hasText(DOWNLOAD_REQUEST) } &&
            type.methods.any { it.name == "<init>" && it.takes().firstOrNull() == A_URI }
    }
    val request0 = request.methods.single { it.name == "<init>" && it.takes().firstOrNull() == A_URI }
    val end = offlineClass("the end of a download") { type ->
        type.methods.any { it.returnType == "V" && it.takes() == listOf(A_THROWABLE) && it.calls(result) } &&
            type.methods.any { it.returnType == "V" && it.takes() == listOf(AN_OBJECT) && it.calls(result) }
    }
    val bad = end.methods.single { it.returnType == "V" && it.takes() == listOf(A_THROWABLE) && it.calls(result) }
    val good = end.methods.single { it.returnType == "V" && it.takes() == listOf(AN_OBJECT) && it.calls(result) }
    val javaRequests = filter { it.superclass == CRONET_JAVA_REQUEST }.map { it.type }.toSet()
    val open = offlineMethod("Maps' own engine's connection") { method ->
        val code = method.offlineCode()
        code.any { it.opensUrl() } && code.any { (it.offlineReference() as? FieldReference)?.let { field ->
            field.type == HTTP_CONNECTION && field.definingClass in javaRequests } == true && it.opcode == Opcode.IPUT_OBJECT }
    }

    // The store: the call behind its name's text logs the error.
    val named = next.offlineCode().let { code -> code[code.indexOfFirst { stringReferenceOf(it)?.string == NEXT_DOWNLOAD } + 1].offlineCall() }
        ?: notOffline("the store's name is not logged")
    val store = offlineClass("the offline store") { it.type == named.definingClass }
    val storeError = store.methods.single { it.name == named.name && it.takes() == listOf(A_STRING, AN_EXCEPTION) && it.returnType == "V" }
    val storeBroken = store.methods.single { it.returnType == "Z" && it.takes().isEmpty() && !AccessFlags.STATIC.isSet(it.accessFlags) }
    if (storeBroken.offlineCode().count { it.opcode == Opcode.RETURN } != 1) notOffline("unexpected $storeBroken")

    val listRequest = offlineMethod("the request for the list") { it.hasText(LIST_REQUEST) }
    val listAnswer = offlineMethod("the answer with the list") { it.hasText(LIST_ANSWER) }
    listRequest.byteResults()
    if (listAnswer.takes().drop(1) != listOf("I", "I")) notOffline("unexpected $listAnswer")
    listAnswer.byteResults()
    val account = offlineMethod("the map's account") { it.hasText(NO_ACCOUNT) }
    val tested = offlineMethod("the end of the request") { it.calls(listAnswer) }.offlineCode()
        .filter { it.opcode == Opcode.INSTANCE_OF }.map { (it.offlineReference() as TypeReference).type }.toSet()
    val listError = offlineClass("the request's error") { it.type in tested && it.superclass == A_RUNTIME_EXCEPTION }
        .methods.single { it.name == "<init>" && it.takes().size == 2 && it.takes()[1] == A_THROWABLE }
    listError.afterSuper()

    // The request for the list goes out as the first argument of the one call with three that returns a future.
    val listMessage = listRequest.offlineCode().mapNotNull { it.offlineCall() }
        .singleOrNull { it.returnType == LISTENABLE_FUTURE && it.parameterTypes.size == 3 }?.parameterTypes?.first()?.toString()
        ?: notOffline("the request for the list is not sent in $listRequest")
    val kinds = kindsOf(listMessage)
    // Which field holds a header's name: the first one written behind its text.
    val names = offlineMethodOrStatic("the header names") { method ->
        method.name == "<clinit>" && method.hasText(CERTIFICATE_HEADER) && method.hasText(PACKAGE_HEADER) && method.hasText("X-Gmm-Client-bin")
    }.offlineCode()
    val headerNames = listOf(CERTIFICATE_HEADER, PACKAGE_HEADER).associateBy { header ->
        val at = names.indexOfFirst { stringReferenceOf(it)?.string == header }
        names.drop(at).first { it.opcode == Opcode.SPUT_OBJECT }.offlineReference().toString()
    }
    val sender = offlineMethod("the request's headers") { method ->
        headerNames.keys.all { name -> method.offlineCode().any { it.opcode == Opcode.SGET_OBJECT && it.offlineReference().toString() == name } }
    }
    sender.headerValues(headerNames)
    val senderClass = single { it.type == sender.definingClass }
    val senderRequest = senderClass.instanceFields.singleOrNull { it.type in kinds }?.let { "${senderClass.type}->${it.name}:${it.type}" }
        ?: notOffline("${senderClass.type} holds no request")
    val senderMade = senderClass.methods.singleOrNull { it.name == "<init>" } ?: notOffline("${senderClass.type} has several constructors")
    senderMade.offlineCode().let { code ->
        // One end, which nothing jumps to: what goes in front of it always runs.
        var address = 0
        val addresses = code.map { address.also { _ -> address += it.codeUnits } }
        val jumps = code.indices.mapNotNull { (code[it] as? OffsetInstruction)?.codeOffset?.plus(addresses[it]) }
        if (senderMade.takes().size < 2 || senderMade.takes().take(2).any { it == "J" || it == "D" } || code.last().opcode != Opcode.RETURN_VOID ||
            code.count { it.opcode == Opcode.RETURN_VOID } != 1 || addresses.last() in jumps
        ) notOffline("unexpected $senderMade")
    }
    return OfflineCode(
        next, result, http, engine, ask, listener, request, request0, end, bad, good, open,
        storeError, storeBroken, listRequest, listError, listAnswer, account, listMessage, sender, senderMade, senderRequest, headerNames,
    )
}

/** A class and everything it extends or implements, as far as it is in the APK. */
private fun List<ClassDef>.kindsOf(type: String): Set<String> {
    val byType = associateBy { it.type }
    val found = mutableSetOf<String>()
    val open = ArrayDeque(listOf(type))
    while (open.isNotEmpty()) {
        val next = open.removeFirst()
        if (next == AN_OBJECT || !found.add(next)) continue
        byType[next]?.let { open += it.interfaces; it.superclass?.let { parent -> open += parent } }
    }
    return found
}

/** Before which call, and in which register, a header's value is ready. */
private data class HeaderValue(val at: Int, val register: Int, val header: String)

/** The values of [names]' headers: each name is read from its field, then goes with its value into the next call that takes both. */
private fun Method.headerValues(names: Map<String, String>): List<HeaderValue> {
    val code = offlineCode()
    return names.map { (field, header) ->
        val read = code.indices.singleOrNull { code[it].opcode == Opcode.SGET_OBJECT && code[it].offlineReference().toString() == field }
            ?: notOffline("$header is not read once in $this")
        val name = (code[read] as OneRegisterInstruction).registerA
        val at = (read + 1..minOf(read + 14, code.lastIndex)).firstOrNull {
            val call = code[it] as? FiveRegisterInstruction
            call != null && call.registerCount == 3 && call.registerD == name && code[it].opcode == Opcode.INVOKE_VIRTUAL
        } ?: notOffline("$header gets no value in $this")
        if ((read + 1 until at).any { code[it] is OffsetInstruction }) notOffline("$header has a choice of values in $this")
        HeaderValue(at, (code[at] as FiveRegisterInstruction).registerE, header)
    }
}

private val OFFLINE_HOOKS = listOf(
    Triple("country", listOf(A_STRING), A_STRING),
    Triple("request", listOf(AN_OBJECT, "Z"), "V"),
    Triple("sending", listOf(AN_OBJECT), "V"),
    Triple("certificate", listOf(A_STRING), A_STRING),
    Triple("packageName", listOf(A_STRING), A_STRING),
    Triple("engine", listOf(AN_OBJECT), AN_OBJECT),
    Triple("openConnection", listOf(A_URL), A_CONNECTION),
    Triple("checked", listOf(), "V"),
    Triple("incognito", listOf(), "V"),
    Triple("storeFailed", listOf(A_STRING, A_THROWABLE), "V"),
    Triple("storeBroken", listOf("Z"), "V"),
    Triple("listAsked", listOf(), "V"),
    Triple("listContents", listOf(BYTES), "V"),
    Triple("noAccount", listOf(), "V"),
    Triple("listFailed", listOf(AN_OBJECT, A_THROWABLE), "V"),
    Triple("listJudged", listOf("I", "I"), "V"),
    Triple("listAnswer", listOf(BYTES), "V"),
    Triple("listVerdict", listOf(BYTES), "V"),
    Triple("queued", listOf(A_URI), "V"),
    Triple("asked", listOf(A_STRING), "V"),
    Triple("listening", listOf(AN_OBJECT), "V"),
    Triple("answered", listOf(AN_OBJECT, AN_OBJECT, AN_OBJECT), "V"),
    Triple("received", listOf(AN_OBJECT, AN_OBJECT, AN_OBJECT), "V"),
    Triple("broke", listOf(AN_OBJECT, AN_OBJECT, AN_OBJECT, AN_OBJECT), "V"),
    Triple("failed", listOf(A_THROWABLE), "V"),
    Triple("succeeded", listOf(), "V"),
    Triple("finished", listOf(A_STRING), "V"),
)

private fun notOffline(message: String): Nothing = throw PatchException("Offline downloads: $message")
private fun Method.offlineCode(): List<Instruction> = implementation?.instructions?.toList() ?: emptyList()
private fun Method.takes() = parameterTypes.map { it.toString() }
private fun Method.hasText(text: String) = implementation?.instructions?.any { stringReferenceOf(it)?.string == text } == true
private fun Instruction.offlineReference() = (this as? ReferenceInstruction)?.reference
private fun Instruction.offlineCall() = offlineReference() as? MethodReference
private fun Instruction.opensUrl() = offlineCall()?.let {
    it.definingClass == A_URL && it.name == "openConnection" && it.parameterTypes.isEmpty()
} == true
private fun Method.asksCronet() = implementation?.instructions?.any {
    it.offlineCall()?.let { call -> call.definingClass == CRONET_ENGINE && call.name == "newUrlRequestBuilder" } == true
} == true
private fun Method.calls(other: Method) = implementation?.instructions?.any {
    it.offlineCall()?.let { call ->
        call.definingClass == other.definingClass && call.name == other.name &&
            call.parameterTypes.map { type -> type.toString() } == other.takes()
    } == true
} == true

private fun List<ClassDef>.offlineClass(label: String, wanted: (ClassDef) -> Boolean): ClassDef {
    val found = filter(wanted)
    return found.singleOrNull() ?: notOffline("expected one class for $label, found ${found.joinToString { it.type }}")
}

private fun List<ClassDef>.offlineMethodOrStatic(label: String, wanted: (Method) -> Boolean): Method {
    val found = flatMap { it.methods }.filter { it.implementation != null && wanted(it) }
    return found.singleOrNull() ?: notOffline("expected one method for $label, found ${found.joinToString()}")
}

private fun List<ClassDef>.offlineMethod(label: String, wanted: (Method) -> Boolean): Method {
    val method = offlineMethodOrStatic(label, wanted)
    if (AccessFlags.STATIC.isSet(method.accessFlags)) notOffline("$label is static: $method")
    return method
}

/** Behind the first call of a constructor, its superclass's. */
private fun Method.afterSuper(): Int {
    val first = offlineCode().indexOfFirst { it.opcode == Opcode.INVOKE_DIRECT || it.opcode == Opcode.INVOKE_DIRECT_RANGE }
    if (name != "<init>" || first != 0 || offlineCode()[0].offlineCall()?.name != "<init>") notOffline("unexpected constructor $this")
    return 1
}

/** Where a method keeps the first two byte arrays it gets from a call. */
private fun Method.byteResults(): Pair<Int, Int> {
    val code = offlineCode()
    val at = code.indices.filter { code[it].offlineCall()?.returnType == BYTES && code.getOrNull(it + 1)?.opcode == Opcode.MOVE_RESULT_OBJECT }
    if (at.size < 2) notOffline("expected the answer and the verdict in $this, found ${at.size}")
    return at[0] + 1 to at[1] + 1
}
