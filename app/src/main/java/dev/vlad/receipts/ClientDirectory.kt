package dev.vlad.receipts

import com.google.gson.Gson
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import com.google.gson.annotations.SerializedName
import java.util.UUID

internal data class Client(val name: String, val email: String, val id: String = UUID.randomUUID().toString())

internal data class ClientDirectory(
    val clients: List<Client> = emptyList(),
    @SerializedName(value = "selectedId", alternate = ["lastId"]) val selectedId: String? = null
) {
    val selected: Client? get() = clients.find { it.id == selectedId } ?: clients.singleOrNull()

    fun select(id: String): ClientDirectory {
        require(clients.any { it.id == id })
        return copy(selectedId = id)
    }

    fun save(client: Client): ClientDirectory {
        val clean = client.copy(name = client.name.trim(), email = client.email.trim())
        require(clean.name.isNotEmpty() && clean.email.isNotEmpty())
        val updated = clients.filterNot { it.id == clean.id } + clean
        return copy(clients = updated.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name }))
    }

    fun delete(id: String) = copy(clients = clients.filterNot { it.id == id }, selectedId = selectedId?.takeUnless { it == id })

    fun encode(): String = gson.toJson(this)

    companion object {
        private val gson = Gson()
        fun decode(json: String?): ClientDirectory = gson.fromJson(json, ClientDirectory::class.java) ?: ClientDirectory()
    }
}

// Old preset names are suggestions only. The user reviews the name and address before saving.
internal fun presetContacts(values: Map<String, *>): List<Client> = values.mapNotNull { (name, value) ->
    if (value !is String) return@mapNotNull null
    try {
        val recipient = JsonParser.parseString(value).takeIf { it.isJsonObject }
            ?.asJsonObject?.get("recipient")?.takeIf { it.isJsonPrimitive }?.asString?.trim()
        if (recipient.isNullOrEmpty()) null else Client(name, recipient)
    } catch (_: JsonParseException) {
        null
    }
}.sortedBy { it.name }
