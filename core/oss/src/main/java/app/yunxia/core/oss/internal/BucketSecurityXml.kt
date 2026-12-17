package app.yunxia.core.oss.internal

import app.yunxia.core.oss.LifecycleSummary
import app.yunxia.core.oss.OssErrorKind
import app.yunxia.core.oss.OssException
import app.yunxia.core.oss.RefererConfig
import app.yunxia.core.oss.VersioningStatus
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.net.URLDecoder

/** One incomplete multipart upload from ListMultipartUploads (key already URL-decoded). */
internal data class MultipartUpload(val key: String, val uploadId: String, val initiatedMillis: Long?)

internal data class MultipartUploadsPage(
    val uploads: List<MultipartUpload>,
    val truncated: Boolean,
    val nextKeyMarker: String?,
    val nextUploadIdMarker: String?,
)

/**
 * Pure parsing and serialisation of the bucket sub-resource documents used by the security checkup
 * (referer, versioning, encryption, logging, lifecycle, multipart uploads). No I/O.
 */
internal object BucketSecurityXml {
    const val ABORT_RULE_ID = "yunxia-abort-incomplete-uploads"

    private val LIFECYCLE_CLOSE = Regex("</LifecycleConfiguration\\s*>")
    private val LIFECYCLE_EMPTY = Regex("<LifecycleConfiguration(\\s[^>]*)?/>")

    /** Parses a response body, turning malformed XML into an [OssException] instead of a parser error. */
    fun parse(body: ByteArray, what: String): Element = try {
        OssXml.parse(body)
    } catch (e: Exception) {
        throw OssException(OssErrorKind.Unknown, message = "Unreadable $what response", cause = e)
    }

    // ------------------------------------------------------------------ referer

    fun parseReferer(body: ByteArray): RefererConfig {
        val root = parse(body, "GetBucketReferer")
        return RefererConfig(
            allowEmptyReferer = bool(OssXml.text(root, "AllowEmptyReferer")) ?: true,
            allowTruncateQueryString = bool(OssXml.text(root, "AllowTruncateQueryString")),
            truncatePath = bool(OssXml.text(root, "TruncatePath")),
            referers = refererList(OssXml.child(root, "RefererList")),
            blacklist = refererList(OssXml.child(root, "RefererBlacklist")),
        )
    }

    /**
     * PutBucketReferer body. RefererList is required by OSS and always written (empty clears the
     * whitelist); the truncation flags and the blacklist are omitted when unset so OSS keeps its defaults.
     */
    fun refererXml(config: RefererConfig): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>")
        append("<RefererConfiguration>")
        append("<AllowEmptyReferer>").append(config.allowEmptyReferer).append("</AllowEmptyReferer>")
        config.allowTruncateQueryString?.let {
            append("<AllowTruncateQueryString>").append(it).append("</AllowTruncateQueryString>")
        }
        config.truncatePath?.let { append("<TruncatePath>").append(it).append("</TruncatePath>") }
        val referers = clean(config.referers)
        if (referers.isEmpty()) {
            append("<RefererList/>")
        } else {
            append("<RefererList>")
            referers.forEach { append("<Referer>").append(OssXml.escape(it)).append("</Referer>") }
            append("</RefererList>")
        }
        val blacklist = clean(config.blacklist)
        if (blacklist.isNotEmpty()) {
            append("<RefererBlacklist>")
            blacklist.forEach { append("<Referer>").append(OssXml.escape(it)).append("</Referer>") }
            append("</RefererBlacklist>")
        }
        append("</RefererConfiguration>")
    }

    private fun refererList(list: Element?): List<String> =
        list?.let { l -> clean(OssXml.children(l, "Referer").map { it.textContent.orEmpty() }) }.orEmpty()

    private fun clean(values: List<String>): List<String> = values.map { it.trim() }.filter { it.isNotEmpty() }

    private fun bool(value: String?): Boolean? = when (value?.trim()?.lowercase()) {
        "true" -> true
        "false" -> false
        else -> null
    }

    // ------------------------------------------------------------------ versioning / encryption / logging

    fun parseVersioning(body: ByteArray): VersioningStatus {
        val root = parse(body, "GetBucketVersioning")
        return when (OssXml.text(root, "Status")?.trim()) {
            "Enabled" -> VersioningStatus.Enabled
            "Suspended" -> VersioningStatus.Suspended
            else -> VersioningStatus.Off
        }
    }

    const val VERSIONING_ENABLED_XML =
        "<?xml version=\"1.0\" encoding=\"UTF-8\"?>" +
            "<VersioningConfiguration><Status>Enabled</Status></VersioningConfiguration>"

    /** SSEAlgorithm ("AES256", "KMS", "SM4"), or null when the rule names none. */
    fun parseEncryption(body: ByteArray): String? {
        val root = parse(body, "GetBucketEncryption")
        val byDefault = OssXml.child(root, "ApplyServerSideEncryptionByDefault") ?: return null
        return OssXml.text(byDefault, "SSEAlgorithm")?.trim()?.takeIf { it.isNotEmpty() }
    }

    const val ENCRYPTION_AES256_XML =
        "<?xml version=\"1.0\" encoding=\"UTF-8\"?>" +
            "<ServerSideEncryptionRule><ApplyServerSideEncryptionByDefault>" +
            "<SSEAlgorithm>AES256</SSEAlgorithm>" +
            "</ApplyServerSideEncryptionByDefault></ServerSideEncryptionRule>"

    fun parseLoggingEnabled(body: ByteArray): Boolean =
        OssXml.child(parse(body, "GetBucketLogging"), "LoggingEnabled") != null

    // ------------------------------------------------------------------ lifecycle

    /** [xml] null means the bucket has no lifecycle configuration (NoSuchLifecycle). */
    fun lifecycleSummary(xml: String?): LifecycleSummary {
        if (xml == null) return LifecycleSummary(ruleCount = 0, abortsIncompleteUploads = false)
        val rules = lifecycleRules(xml)
        return LifecycleSummary(
            ruleCount = rules.size,
            abortsIncompleteUploads = rules.any { isWholeBucketAbortRule(it) },
        )
    }

    private fun lifecycleRules(xml: String): List<Element> =
        OssXml.children(parse(xml.toByteArray(Charsets.UTF_8), "GetBucketLifecycle"), "Rule")

    /**
     * An enabled rule that aborts incomplete uploads after a number of days, for every object: empty
     * prefix, no tags and no (non-empty) filter. A CreatedBeforeDate-only rule does not count, because it
     * never cleans up uploads started after that date.
     */
    fun isWholeBucketAbortRule(rule: Element): Boolean {
        if (OssXml.text(rule, "Status")?.trim() != "Enabled") return false
        val abort = OssXml.child(rule, "AbortMultipartUpload") ?: return false
        if (OssXml.text(abort, "Days")?.trim()?.toIntOrNull() == null) return false
        if (!OssXml.text(rule, "Prefix").isNullOrEmpty()) return false
        if (OssXml.children(rule, "Tag").isNotEmpty()) return false
        val filter = OssXml.child(rule, "Filter")
        if (filter != null && hasElementChildren(filter)) return false
        return true
    }

    private fun hasElementChildren(e: Element): Boolean {
        val nodes = e.childNodes
        for (i in 0 until nodes.length) if (nodes.item(i).nodeType == Node.ELEMENT_NODE) return true
        return false
    }

    fun abortRuleXml(id: String, days: Int): String =
        "<Rule><ID>${OssXml.escape(id)}</ID><Prefix></Prefix><Status>Enabled</Status>" +
            "<AbortMultipartUpload><Days>$days</Days></AbortMultipartUpload></Rule>"

    /**
     * Returns the document to PUT so that the bucket aborts incomplete uploads after [days] days, or
     * null when [existingXml] already has such a rule. The new rule is inserted as text right before
     * the closing tag, so every byte of the existing rules is kept. [existingXml] null creates a new
     * document.
     */
    fun withAbortRule(existingXml: String?, days: Int): String? {
        require(days >= 1) { "days must be at least 1, was $days" }
        if (existingXml == null) {
            return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>" +
                "<LifecycleConfiguration>${abortRuleXml(ABORT_RULE_ID, days)}</LifecycleConfiguration>"
        }
        val rules = lifecycleRules(existingXml)
        if (rules.any { isWholeBucketAbortRule(it) }) return null
        val ids = rules.mapNotNull { OssXml.text(it, "ID")?.trim() }.toSet()
        val rule = abortRuleXml(uniqueId(ids), days)

        LIFECYCLE_CLOSE.findAll(existingXml).lastOrNull()?.let { close ->
            return existingXml.substring(0, close.range.first) + rule + existingXml.substring(close.range.first)
        }
        LIFECYCLE_EMPTY.find(existingXml)?.let { empty ->
            val open = "<LifecycleConfiguration${empty.groupValues[1]}>"
            return existingXml.replaceRange(empty.range, "$open$rule</LifecycleConfiguration>")
        }
        throw OssException(OssErrorKind.Unknown, message = "Unexpected GetBucketLifecycle document")
    }

    fun uniqueId(existing: Set<String>): String {
        if (ABORT_RULE_ID !in existing) return ABORT_RULE_ID
        var n = 2
        while ("$ABORT_RULE_ID-$n" in existing) n++
        return "$ABORT_RULE_ID-$n"
    }

    // ------------------------------------------------------------------ multipart uploads

    fun parseMultipartUploads(body: ByteArray): MultipartUploadsPage {
        val root = parse(body, "ListMultipartUploads")
        val urlEncoded = OssXml.text(root, "EncodingType")?.trim().equals("url", ignoreCase = true)
        fun decode(s: String?): String? = if (s != null && urlEncoded) URLDecoder.decode(s, "UTF-8") else s
        val uploads = OssXml.children(root, "Upload").mapNotNull { u ->
            val key = decode(OssXml.text(u, "Key")) ?: return@mapNotNull null
            val id = OssXml.text(u, "UploadId")?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            MultipartUpload(key, id, OssXml.text(u, "Initiated")?.let { ClockSkew.parseIso8601(it) })
        }
        return MultipartUploadsPage(
            uploads = uploads,
            truncated = OssXml.text(root, "IsTruncated")?.trim().equals("true", ignoreCase = true),
            nextKeyMarker = decode(OssXml.text(root, "NextKeyMarker"))?.takeIf { it.isNotEmpty() },
            nextUploadIdMarker = OssXml.text(root, "NextUploadIdMarker")?.trim()?.takeIf { it.isNotEmpty() },
        )
    }
}
