package wormhole.core.transfer.protocol

import wormhole.core.transfer.api.Answer
import wormhole.core.transfer.api.FileSpec
import wormhole.core.transfer.api.Offer
import wormhole.core.transfer.api.TransferError
import wormhole.core.transit.api.TransitHints

/**
 * Serialization of the original file-transfer application messages.
 *
 * Wire truth (verified from pinned upstream source, notes5/arbitration_phase_names.md):
 * application messages are JSON dicts inside NUMERIC mailbox phases carrying
 * keys `transit`, `offer`, `answer`, `error`. This class builds/parses those
 * keys; phase selection is the caller's responsibility.
 */
object ApplicationMessage {

    // ---- Builders ---------------------------------------------------------

    fun transitMessage(hints: TransitHints): ByteArray = encode(
        Json.obj("transit" to hintsToJson(hints))
    )

    fun offerMessage(offer: Offer): ByteArray = encode(
        Json.obj("offer" to when (offer) {
            is Offer.Text -> Json.obj("message" to Json.str(offer.message))
            is Offer.Files -> if (offer.files.size == 1) {
                Json.obj("file" to fileToJson(offer.files.single()))
            } else {
                // Pinned upstream has no multi-file offer shape; multiple files
                // must be sent as a directory ZIP offer (see DirectoryTransferEngine).
                throw TransferError.UnsupportedContent("pinned protocol has no multi-file offer; use directory offer")
            }
            is Offer.Directory -> Json.obj("directory" to Json.obj(
                "mode" to Json.str(offer.mode),
                "dirname" to Json.str(offer.dirname),
                "zipsize" to Json.num(offer.zipsize),
                "numbytes" to Json.num(offer.numbytes),
                "numfiles" to Json.num(offer.numfiles.toLong()),
            ))
        })
    )

    fun answerMessage(answer: Answer): ByteArray = encode(when (answer) {
        Answer.AcceptFile -> Json.obj("answer" to Json.obj("file_ack" to Json.str("ok")))
        Answer.AcceptMessage -> Json.obj("answer" to Json.obj("message_ack" to Json.str("ok")))
        is Answer.Reject -> Json.obj("error" to Json.str(answer.reason ?: "transfer rejected"))
        is Answer.Error -> Json.obj("error" to Json.str(answer.detail))
    })

    fun errorMessage(detail: String): ByteArray =
        encode(Json.obj("error" to Json.str(detail)))

    // ---- Parsers ----------------------------------------------------------

    fun parse(bytes: ByteArray): ParsedMessage {
        val root = try {
            Json.parse(bytes.toString(Charsets.UTF_8))
        } catch (e: TransferError) {
            throw e
        } catch (e: Exception) {
            throw TransferError.ProtocolViolation("malformed application JSON")
        }
        if (root !is JsonValue.Obj) throw TransferError.ProtocolViolation("application message must be an object")
        return ParsedMessage(
            transit = root.obj("transit")?.let { parseTransit(it) },
            offer = root.obj("offer")?.let { parseOffer(it) },
            answer = root.obj("answer")?.let { parseAnswer(it) },
            error = root.optString("error"),
            raw = root,
        )
    }

    fun parseTransit(root: JsonValue.Obj): TransitHints {
        val abilities = (root.arr("abilities-v1") ?: emptyList()).mapNotNull { (it as? JsonValue.Str)?.value }
        val hints = (root.arr("hints-v1") ?: emptyList()).mapNotNull { entry ->
            (entry as? JsonValue.Obj)?.fields?.mapValues { valueToAny(it.value) }
        }
        return TransitHints(abilities, hints)
    }

    private fun parseOffer(root: JsonValue.Obj): Offer {
        root.optString("message")?.let { return Offer.Text(it) }
        root.obj("file")?.let { f ->
            val name = f.optString("filename") ?: throw TransferError.InvalidOffer("missing filename")
            val size = f.optLong("filesize", -1)
            validate(name, size)
            val mtime = f.optLong("mtime", -1).takeIf { it >= 0 }
            return Offer.Files(listOf(FileSpec(name, size, mtime)))
        }
        root.obj("directory")?.let { d ->
            val dirname = d.optString("dirname") ?: throw TransferError.InvalidOffer("missing dirname")
            if (dirname.isEmpty() || dirname.length > 1024) throw TransferError.InvalidOffer("invalid dirname")
            val mode = d.optString("mode") ?: "zipfile/deflated"
            if (mode != "zipfile/deflated") throw TransferError.UnsupportedContent("directory mode: $mode")
            return Offer.Directory(
                dirname = dirname,
                mode = mode,
                zipsize = d.optLong("zipsize", -1),
                numbytes = d.optLong("numbytes", -1),
                numfiles = d.optInt("numfiles", -1),
            )
        }
        throw TransferError.InvalidOffer("offer has no recognized content")
    }

    private fun parseAnswer(root: JsonValue.Obj): Answer = when {
        root.optString("file_ack") == "ok" -> Answer.AcceptFile
        root.optString("message_ack") == "ok" -> Answer.AcceptMessage
        else -> Answer.Error("unrecognized answer")
    }

    private fun validate(name: String, size: Long) {
        if (name.isEmpty() || name.length > 1024) throw TransferError.InvalidOffer("invalid filename")
        if (size < 0) throw TransferError.InvalidOffer("invalid filesize")
        if (name.contains('\u0000')) throw TransferError.InvalidOffer("NUL in filename")
    }

    data class ParsedMessage(
        val transit: TransitHints?,
        val offer: Offer?,
        val answer: Answer?,
        val error: String?,
        val raw: JsonValue.Obj,
    )

    private fun encode(v: JsonValue): ByteArray = Json.stringify(v).toByteArray(Charsets.UTF_8)

    private fun fileToJson(spec: FileSpec): JsonValue.Obj {
        val fields = LinkedHashMap<String, JsonValue>()
        fields["filename"] = Json.str(spec.filename)
        fields["filesize"] = Json.num(spec.filesize)
        spec.mtime?.let { fields["mtime"] = Json.num(it) }
        return JsonValue.Obj(fields)
    }

    private fun hintsToJson(hints: TransitHints): JsonValue.Obj {
        val fields = LinkedHashMap<String, JsonValue>()
        fields["abilities-v1"] = JsonValue.Arr(hints.abilitiesV1.map { Json.str(it) })
        fields["hints-v1"] = JsonValue.Arr(hints.hintsV1.map { hint ->
            JsonValue.Obj(LinkedHashMap<String, JsonValue>().apply {
                for ((k, v) in hint) this[k] = anyToJson(v)
            })
        })
        return JsonValue.Obj(fields)
    }

    private fun anyToJson(v: Any?): JsonValue = when (v) {
        null -> JsonValue.Null
        is String -> Json.str(v)
        is Number -> JsonValue.Num(v.toDouble(), v.toString())
        is Boolean -> Json.bool(v)
        is Map<*, *> -> JsonValue.Obj(LinkedHashMap<String, JsonValue>().apply {
            for ((k, value) in v) this[k.toString()] = anyToJson(value)
        })
        is List<*> -> JsonValue.Arr(v.map { anyToJson(it) })
        else -> Json.str(v.toString())
    }

    private fun valueToAny(v: JsonValue): Any? = when (v) {
        JsonValue.Null -> null
        is JsonValue.Bool -> v.value
        is JsonValue.Num -> v.value
        is JsonValue.Str -> v.value
        is JsonValue.Arr -> v.items.map { valueToAny(it) }
        is JsonValue.Obj -> v.fields.mapValues { valueToAny(it.value) }
    }
}
