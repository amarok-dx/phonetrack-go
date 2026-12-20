package app.phonetrackgo

import android.content.Context
import com.google.gson.Gson
import com.nextcloud.android.sso.QueryParam
import com.nextcloud.android.sso.aidl.NextcloudRequest
import com.nextcloud.android.sso.api.NextcloudAPI
import com.nextcloud.android.sso.model.SingleSignOnAccount

private class Get(val api: NextcloudAPI) {
    /** PhoneTrack page routes (not "api/"); the OCS-APIRequest header replaces the CSRF token. */
    fun page(method: String, path: String, body: String? = null): String {
        val b = NextcloudRequest.Builder().setMethod(method).setUrl("/index.php/apps/phonetrack/$path")
            .setHeader(HashMap<String, List<String>>().apply {
                // The Nextcloud app adds OCS-APIRequest itself and rejects requests that already have it
                put("Content-Type", arrayListOf("application/json"))
            })
        body?.let { b.setRequestBody(it) }
        return api.performNetworkRequestV2(b.build()).body.use { it.readBytes().decodeToString() }
    }

    operator fun invoke(path: String, query: Map<String, String> = emptyMap()): String {
        val r = NextcloudRequest.Builder().setMethod("GET").setUrl("/index.php/apps/phonetrack/api/$path")
            .setParameter(ArrayList(query.map { QueryParam(it.key, it.value) })).build()
        return api.performNetworkRequestV2(r).body.use { it.readBytes().decodeToString() }
    }
}

private fun <T> nextcloud(c: Context, account: SingleSignOnAccount, block: (Get) -> T): T =
    NextcloudAPI(c, account, Gson()).use { block(Get(it)) }

/** PhoneTrack sessions available to the Nextcloud app account. */
fun sessions(c: Context, account: SingleSignOnAccount): List<Session> =
    nextcloud(c, account) { get -> parseSessions(get("getsessions")) }

fun lastPositions(c: Context, account: SingleSignOnAccount, token: String): String =
    nextcloud(c, account) { get -> get("getuserlastpositions/$token") }

const val PAGE = 1000

/**
 * Device points since a given time. "limit" is not sent: Nextcloud rejects (400) values outside its range,
 * while the default 1000 passes; further pages via "offset".
 */
fun history(c: Context, account: SingleSignOnAccount, token: String, since: Long, device: String): List<Fix> =
    nextcloud(c, account) { get ->
        val all = ArrayList<Fix>()
        for (page in 0 until 20) {
            val part = parseHistory(get("getuserpositions/$token", mapOf("tsmin" to "$since", "offset" to "${page * PAGE}")), device)
            all.addAll(part)
            if (part.size < PAGE) break
        }
        all
    }

fun ownDevice(c: Context, account: SingleSignOnAccount, token: String, device: String): OwnDevice? =
    nextcloud(c, account) { get -> findOwnDevice(get.page("GET", "sessions"), token, device) }

/** Sets notification geofences (enter, leave) for each zone, replacing old ones of the same name. */
fun saveAlerts(c: Context, account: SingleSignOnAccount, token: String, device: String, me: String, endpoint: String,
               wanted: List<Triple<Zone, Boolean, Boolean>>) =
    nextcloud(c, account) { get ->
        val d = findOwnDevice(get.page("GET", "sessions"), token, device) ?: error(c.getString(R.string.owner_only))
        val base = "session/${d.sessionId}/device/${d.deviceId}/geofence"
        for ((zone, enter, leave) in wanted) {
            d.fences.filter { it.name == fenceName(me, zone.name) }.forEach { get.page("DELETE", "$base/${it.id}") }
            if (enter || leave) get.page("POST", base, fenceBody(me, device, zone, endpoint, enter, leave))
        }
    }

fun ownDevices(c: Context, account: SingleSignOnAccount, token: String): Map<String, OwnDevice>? =
    nextcloud(c, account) { get -> findOwnDevices(get.page("GET", "sessions"), token) }

/** After a zone is renamed or deleted, moves (or removes) its geofences on all devices. */
fun moveAlerts(c: Context, account: SingleSignOnAccount, token: String, me: String, endpoint: String, old: String, new: Zone?) =
    nextcloud(c, account) { get ->
        for ((device, d) in findOwnDevices(get.page("GET", "sessions"), token).orEmpty()) {
            val base = "session/${d.sessionId}/device/${d.deviceId}/geofence"
            d.fences.filter { it.name == fenceName(me, old) }.forEach {
                get.page("DELETE", "$base/${it.id}")
                if (new != null) get.page("POST", base,
                    fenceBody(me, device, new, endpoint, it.urlEnter.isNotEmpty(), it.urlLeave.isNotEmpty()))
            }
        }
    }

fun createSession(c: Context, account: SingleSignOnAccount): String =
    nextcloud(c, account) { get ->
        createdToken(get("createsession/" + SESSION.replace(" ", "%20"))) ?: error(c.getString(R.string.session_not_created))
    }
