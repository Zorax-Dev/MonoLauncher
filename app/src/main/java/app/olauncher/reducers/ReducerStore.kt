package app.olauncher.reducers

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Single-process JSON-backed store for MonoLauncher Reducers & Usage stats.
 * Stored in MODE_PRIVATE SharedPreferences with allowBackup="false".
 */
object ReducerStore {
    private const val PREFS_NAME = "mono_reducers"
    private const val KEY_STATE = "state_json"
    private const val KEY_LOGS = "block_logs_json"
    private const val KEY_CRAVINGS = "cravings_json"
    private const val KEY_REEL_DATE = "reel_date"
    private const val KEY_REEL_COUNT = "reel_count"
    private const val KEY_REEL_HISTORY = "reel_history_json"
    private const val KEY_FOCUS_MINUTES = "focus_minutes_total"
    private const val KEY_BLOCKS_DATE = "blocks_date"
    private const val KEY_BLOCKS_TODAY = "blocks_today"
    private const val KEY_DND_BY_US = "dnd_turned_on_by_us"
    private const val MAX_LOGS = 100
    private const val MAX_CRAVINGS = 60

    @Volatile
    private var cachedState: ReducerState? = null
    @Volatile
    var stateVersion: Int = 0
        private set
    @Volatile
    private var cachedTodayKey: String = ""
    @Volatile
    private var cachedNextMidnightMs: Long = 0L
    @Volatile
    private var cachedReelDate: String? = null
    @Volatile
    private var cachedReelCount: Int = 0
    private var cachedReelHistory: JSONObject? = null
    private val listeners = CopyOnWriteArrayList<(ReducerState) -> Unit>()

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun todayKey(): String {
        val now = System.currentTimeMillis()
        if (now < cachedNextMidnightMs && cachedTodayKey.isNotEmpty()) return cachedTodayKey
        synchronized(this) {
            if (now < cachedNextMidnightMs && cachedTodayKey.isNotEmpty()) return cachedTodayKey
            val cal = Calendar.getInstance()
            val key = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(now))
            cal.timeInMillis = now
            cal.add(Calendar.DAY_OF_YEAR, 1)
            cal.set(Calendar.HOUR_OF_DAY, 0)
            cal.set(Calendar.MINUTE, 0)
            cal.set(Calendar.SECOND, 0)
            cal.set(Calendar.MILLISECOND, 0)
            cachedTodayKey = key
            cachedNextMidnightMs = cal.timeInMillis
            return key
        }
    }

    fun addListener(listener: (ReducerState) -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: (ReducerState) -> Unit) {
        listeners.remove(listener)
    }

    fun get(context: Context): ReducerState {
        cachedState?.let { return it }
        synchronized(this) {
            cachedState?.let { return it }
            val loaded = decodeState(prefs(context).getString(KEY_STATE, null))
            cachedState = loaded
            return loaded
        }
    }

    fun update(context: Context, transform: (ReducerState) -> ReducerState): ReducerState {
        val next = synchronized(this) {
            val updated = transform(get(context))
            cachedState = updated
            stateVersion++
            prefs(context).edit { putString(KEY_STATE, encodeState(updated).toString()) }
            updated
        }
        listeners.forEach { it(next) }
        return next
    }

    // Daily counters & logs

    fun getTodayReelCount(context: Context): Int {
        val today = todayKey()
        if (cachedReelDate == today) return cachedReelCount
        synchronized(this) {
            if (cachedReelDate == today) return cachedReelCount
            val p = prefs(context)
            val savedDate = p.getString(KEY_REEL_DATE, "")
            val count = if (savedDate == today) p.getInt(KEY_REEL_COUNT, 0) else 0
            cachedReelDate = today
            cachedReelCount = count
            return count
        }
    }

    fun incrementReelCount(context: Context): Int {
        val today = todayKey()
        val p = prefs(context)
        val (next, historyStr) = synchronized(this) {
            val base = if (cachedReelDate == today) cachedReelCount
            else if (p.getString(KEY_REEL_DATE, "") == today) p.getInt(KEY_REEL_COUNT, 0) else 0
            val updated = base + 1
            cachedReelDate = today
            cachedReelCount = updated
            val history = cachedReelHistory ?: runCatching {
                JSONObject(p.getString(KEY_REEL_HISTORY, "{}") ?: "{}")
            }.getOrDefault(JSONObject()).also { cachedReelHistory = it }
            history.put(today, updated)
            if (history.length() > 30) {
                val keys = history.keys().asSequence().toList().sorted()
                keys.dropLast(30).forEach(history::remove)
            }
            updated to history.toString()
        }
        p.edit {
            putString(KEY_REEL_DATE, today)
            putInt(KEY_REEL_COUNT, next)
            putString(KEY_REEL_HISTORY, historyStr)
        }
        return next
    }

    fun getReelCountForDate(context: Context, dateKey: String): Int {
        if (dateKey == todayKey()) return getTodayReelCount(context)
        synchronized(this) {
            val history = cachedReelHistory ?: runCatching {
                JSONObject(prefs(context).getString(KEY_REEL_HISTORY, "{}") ?: "{}")
            }.getOrDefault(JSONObject()).also { cachedReelHistory = it }
            return history.optInt(dateKey, 0)
        }
    }

    fun getTodayBlockCount(context: Context): Int {
        val p = prefs(context)
        return if (p.getString(KEY_BLOCKS_DATE, "") == todayKey()) p.getInt(KEY_BLOCKS_TODAY, 0) else 0
    }

    fun getFocusMinutesTotal(context: Context): Int =
        prefs(context).getInt(KEY_FOCUS_MINUTES, 0)

    fun addFocusMinutes(context: Context, minutes: Int) {
        if (minutes <= 0) return
        val p = prefs(context)
        p.edit { putInt(KEY_FOCUS_MINUTES, p.getInt(KEY_FOCUS_MINUTES, 0) + minutes) }
    }

    fun recordBlockEvent(context: Context, source: String, target: String, detail: String = "") {
        val p = prefs(context)
        if (source != ReducerConstants.SOURCE_INTENT) {
            val today = todayKey()
            val next = if (p.getString(KEY_BLOCKS_DATE, "") == today) p.getInt(KEY_BLOCKS_TODAY, 0) + 1 else 1
            p.edit {
                putString(KEY_BLOCKS_DATE, today)
                putInt(KEY_BLOCKS_TODAY, next)
            }
        }
        val arr = runCatching { JSONArray(p.getString(KEY_LOGS, "[]")) }.getOrDefault(JSONArray())
        val nextArr = JSONArray()
        nextArr.put(JSONObject().apply {
            put("ts", System.currentTimeMillis())
            put("src", source)
            put("target", target)
            put("detail", detail.take(160))
        })
        for (i in 0 until minOf(arr.length(), MAX_LOGS - 1)) {
            nextArr.put(arr.getJSONObject(i))
        }
        p.edit { putString(KEY_LOGS, nextArr.toString()) }
    }

    fun getBlockEvents(context: Context): List<BlockEvent> {
        val arr = runCatching { JSONArray(prefs(context).getString(KEY_LOGS, "[]")) }.getOrDefault(JSONArray())
        return buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                add(
                    BlockEvent(
                        timestampMs = obj.optLong("ts"),
                        source = obj.optString("src"),
                        target = obj.optString("target"),
                        detail = obj.optString("detail"),
                    )
                )
            }
        }
    }

    fun clearBlockEvents(context: Context) {
        prefs(context).edit { putString(KEY_LOGS, "[]") }
    }

    fun recordCraving(context: Context, before: Int, after: Int) {
        val p = prefs(context)
        val arr = runCatching { JSONArray(p.getString(KEY_CRAVINGS, "[]")) }.getOrDefault(JSONArray())
        val nextArr = JSONArray()
        nextArr.put(JSONObject().apply {
            put("ts", System.currentTimeMillis())
            put("before", before)
            put("after", after)
        })
        for (i in 0 until minOf(arr.length(), MAX_CRAVINGS - 1)) {
            nextArr.put(arr.getJSONObject(i))
        }
        p.edit { putString(KEY_CRAVINGS, nextArr.toString()) }
    }

    fun getCravings(context: Context): List<CravingRecord> {
        val arr = runCatching { JSONArray(prefs(context).getString(KEY_CRAVINGS, "[]")) }.getOrDefault(JSONArray())
        return buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                add(CravingRecord(obj.optLong("ts"), obj.optInt("before"), obj.optInt("after")))
            }
        }
    }

    fun isDndTurnedOnByUs(context: Context): Boolean = prefs(context).getBoolean(KEY_DND_BY_US, false)
    fun setDndTurnedOnByUs(context: Context, value: Boolean) = prefs(context).edit { putBoolean(KEY_DND_BY_US, value) }

    // JSON codec

    private fun encodeSet(values: Set<String>): JSONArray = JSONArray().apply { values.forEach(::put) }
    private fun decodeSet(arr: JSONArray?): Set<String> = buildSet {
        if (arr != null) for (i in 0 until arr.length()) {
            arr.optString(i).takeIf { it.isNotBlank() }?.let(::add)
        }
    }

    private fun encodeList(values: List<String>): JSONArray = JSONArray().apply { values.forEach(::put) }
    private fun decodeList(arr: JSONArray?): List<String> = buildList {
        if (arr != null) for (i in 0 until arr.length()) {
            arr.optString(i).takeIf { it.isNotBlank() }?.let(::add)
        }
    }

    private fun encodeIntList(values: List<Int>): JSONArray = JSONArray().apply { values.forEach(::put) }
    private fun decodeIntList(arr: JSONArray?, fallback: List<Int>): List<Int> {
        if (arr == null || arr.length() == 0) return fallback
        return buildList { for (i in 0 until arr.length()) add(arr.optInt(i)) }
    }

    private fun encodeWindow(w: TimeWindow) = JSONObject().put("s", w.startMinutes).put("e", w.endMinutes)
    private fun decodeWindow(obj: JSONObject?, fallback: TimeWindow): TimeWindow =
        if (obj == null) fallback else TimeWindow(obj.optInt("s", fallback.startMinutes), obj.optInt("e", fallback.endMinutes))

    private fun encodeState(s: ReducerState): JSONObject = JSONObject().apply {
        put("app", JSONObject().apply {
            put("on", s.appBlocker.enabled)
            put("pkgs", encodeSet(s.appBlocker.packages))
            put("limit", s.appBlocker.dailyLimitMinutes)
            put("schOn", s.appBlocker.scheduleEnabled)
            put("sch", encodeWindow(s.appBlocker.schedule))
            put("unlock", s.appBlocker.unlockMethod.name)
            put("wait", s.appBlocker.waitSeconds)
            put("dur", s.appBlocker.unlockDurationMinutes)
            put("sentence", s.appBlocker.unlockSentence)
            put("cap", s.appBlocker.maxUnlocksPerHour)
        })
        put("reel", JSONObject().apply {
            put("on", s.reelBlocker.enabled)
            put("block", s.reelBlocker.blockReels)
            put("counter", s.reelBlocker.counterOverlay)
            put("limit", s.reelBlocker.dailyReelLimit)
            put("dm", s.reelBlocker.allowInstagramDmReels)
            put("excl", encodeSet(s.reelBlocker.excludedPackages))
            put("unlock", s.reelBlocker.unlockMethod.name)
            put("wait", s.reelBlocker.waitSeconds)
            put("dur", s.reelBlocker.unlockDurationMinutes)
            put("cpOnly", s.reelBlocker.checkpointsOnly)
            put("cpInt", s.reelBlocker.checkpointInterval)
            put("txtSp", s.reelBlocker.counterTextSizeSp)
            put("txtOp", s.reelBlocker.counterTextOpacity)
            put("txtCol", s.reelBlocker.counterTextColor)
            put("bgCol", s.reelBlocker.counterBgColor)
            put("bgOp", s.reelBlocker.counterBgOpacity)
            put("posX", s.reelBlocker.counterPositionX.toDouble())
            put("posY", s.reelBlocker.counterPositionY.toDouble())
        })
        put("kw", JSONObject().apply {
            put("on", s.keywordBlocker.enabled)
            put("list", encodeList(s.keywordBlocker.keywords))
            put("unlock", s.keywordBlocker.unlockMethod.name)
            put("wait", s.keywordBlocker.waitSeconds)
            put("dur", s.keywordBlocker.unlockDurationMinutes)
        })
        put("focus", JSONObject().apply {
            put("on", s.focus.active)
            put("mode", s.focus.blockMode.name)
            put("pkgs", encodeSet(s.focus.packages))
            put("dur", s.focus.durationMinutes)
            put("pomo", s.focus.pomodoroEnabled)
            put("brk", s.focus.breakMinutes)
            put("rounds", s.focus.totalRounds)
            put("cur", s.focus.currentRound)
            put("inBrk", s.focus.inBreak)
            put("dnd", s.focus.autoDnd)
            put("end", s.focus.endsAtMs)
        })
        put("gray", JSONObject().apply {
            put("on", s.grayscale.enabled)
            put("pkgs", encodeSet(s.grayscale.packages))
            put("schOn", s.grayscale.scheduleEnabled)
            put("sch", encodeWindow(s.grayscale.schedule))
        })
        put("mindful", JSONObject().apply {
            put("on", s.mindfulMessage.enabled)
            put("pkgs", encodeSet(s.mindfulMessage.packages))
            put("tpl", s.mindfulMessage.template)
            put("txtSp", s.mindfulMessage.textSizeSp)
            put("txtCol", s.mindfulMessage.textColor)
            put("txtOp", s.mindfulMessage.textOpacity)
            put("bgCol", s.mindfulMessage.bgColor)
            put("bgOp", s.mindfulMessage.bgOpacity)
            put("posX", s.mindfulMessage.positionX.toDouble())
            put("posY", s.mindfulMessage.positionY.toDouble())
        })
        put("uiHider", JSONObject().apply {
            put("on", s.uiHider.enabled)
            put("presets", encodeSet(s.uiHider.enabledPresetIds))
        })
        put("dnd", JSONObject().apply {
            put("on", s.autoDnd.enabled)
            put("sch", encodeWindow(s.autoDnd.schedule))
        })
        put("notif", JSONObject().apply {
            put("on", s.scheduledNotifs.enabled)
            put("times", encodeIntList(s.scheduledNotifs.deliveryMinutes))
            put("allow", encodeSet(s.scheduledNotifs.allowedPackages))
            put("prio", s.scheduledNotifs.allowPriorityConversations)
        })
        put("nudge", JSONObject().apply {
            put("on", s.nudges.enabled)
            put("int", s.nudges.intensity.name)
            put("night", s.nudges.lateNightEnabled)
            put("bed", s.nudges.bedtimeMinutes)
            put("reason", s.nudges.reason)
        })
        put("sip", JSONObject().apply {
            put("on", s.sipStretch.enabled)
            put("pkgs", encodeSet(s.sipStretch.packages))
            put("use", s.sipStretch.usageMinutes)
            put("brk", s.sipStretch.breakMinutes)
            put("end", s.sipStretch.breakEndsAtMs)
        })
        put("artId", s.usageArtId)
        put("artMotion", s.usageArtMotion)
        put("ignoredUsage", encodeSet(s.usageIgnoredPackages))
    }

    private fun decodeState(raw: String?): ReducerState {
        if (raw.isNullOrBlank()) return ReducerState()
        val o = runCatching { JSONObject(raw) }.getOrNull() ?: return ReducerState()
        val app = o.optJSONObject("app")
        val reel = o.optJSONObject("reel")
        val kw = o.optJSONObject("kw")
        val focus = o.optJSONObject("focus")
        val gray = o.optJSONObject("gray")
        val mindful = o.optJSONObject("mindful")
        val uiHider = o.optJSONObject("uiHider")
        val dnd = o.optJSONObject("dnd")
        val notif = o.optJSONObject("notif")
        val nudge = o.optJSONObject("nudge")
        val sip = o.optJSONObject("sip")

        fun unlock(obj: JSONObject?, def: UnlockMethod = UnlockMethod.WAIT_TIMER): UnlockMethod =
            runCatching { UnlockMethod.valueOf(obj?.optString("unlock", def.name) ?: def.name) }.getOrDefault(def)

        return ReducerState(
            appBlocker = app?.let {
                AppBlockerConfig(
                    enabled = it.optBoolean("on"),
                    packages = decodeSet(it.optJSONArray("pkgs")),
                    dailyLimitMinutes = it.optInt("limit", 0),
                    scheduleEnabled = it.optBoolean("schOn"),
                    schedule = decodeWindow(it.optJSONObject("sch"), TimeWindow(9 * 60, 21 * 60)),
                    unlockMethod = unlock(it),
                    waitSeconds = it.optInt("wait", 15).coerceIn(5, 120),
                    unlockDurationMinutes = it.optInt("dur", 5).coerceIn(1, 60),
                    unlockSentence = it.optString("sentence", AppBlockerConfig().unlockSentence),
                    maxUnlocksPerHour = it.optInt("cap", 0).coerceAtLeast(0),
                )
            } ?: AppBlockerConfig(),
            reelBlocker = reel?.let {
                ReelBlockerConfig(
                    enabled = it.optBoolean("on"),
                    blockReels = it.optBoolean("block", true),
                    counterOverlay = it.optBoolean("counter", false),
                    dailyReelLimit = it.optInt("limit", 0).coerceAtLeast(0),
                    allowInstagramDmReels = it.optBoolean("dm", true),
                    excludedPackages = decodeSet(it.optJSONArray("excl")),
                    unlockMethod = unlock(it),
                    waitSeconds = it.optInt("wait", 15).coerceIn(5, 120),
                    unlockDurationMinutes = it.optInt("dur", 5).coerceIn(1, 60),
                    checkpointsOnly = it.optBoolean("cpOnly", false),
                    checkpointInterval = it.optInt("cpInt", 10).let { v ->
                        if (!it.has("posX") && !it.optBoolean("cpOnly", false) && v == 5) 10 else v
                    }.coerceIn(2, 100),
                    counterTextSizeSp = it.optInt("txtSp", 96).let { v ->
                        if (!it.has("posX") && v == 28) 96 else v
                    }.coerceIn(24, 120),
                    counterTextOpacity = it.optInt("txtOp", 80).coerceIn(0, 100),
                    counterTextColor = it.optString("txtCol", "#FFFFFF"),
                    counterBgColor = it.optString("bgCol", "#000000"),
                    counterBgOpacity = it.optInt("bgOp", 0).let { v ->
                        if (!it.has("posX") && v == 70) 0 else v
                    }.coerceIn(0, 100),
                    counterPositionX = it.optDouble("posX", 0.5).toFloat().coerceIn(0f, 1f),
                    counterPositionY = it.optDouble("posY", 0.3).toFloat().coerceIn(0f, 1f),
                )
            } ?: ReelBlockerConfig(),
            keywordBlocker = kw?.let {
                KeywordBlockerConfig(
                    enabled = it.optBoolean("on"),
                    keywords = decodeList(it.optJSONArray("list")),
                    unlockMethod = unlock(it),
                    waitSeconds = it.optInt("wait", 15).coerceIn(5, 120),
                    unlockDurationMinutes = it.optInt("dur", 5).coerceIn(1, 60),
                )
            } ?: KeywordBlockerConfig(),
            focus = focus?.let {
                FocusConfig(
                    active = it.optBoolean("on"),
                    blockMode = runCatching { FocusBlockMode.valueOf(it.optString("mode")) }
                        .getOrDefault(FocusBlockMode.BLOCK_SELECTED),
                    packages = decodeSet(it.optJSONArray("pkgs")),
                    durationMinutes = it.optInt("dur", 25).coerceIn(5, 240),
                    pomodoroEnabled = it.optBoolean("pomo"),
                    breakMinutes = it.optInt("brk", 5).coerceIn(1, 60),
                    totalRounds = it.optInt("rounds", 4).coerceIn(1, 12),
                    currentRound = it.optInt("cur", 1).coerceIn(1, 12),
                    inBreak = it.optBoolean("inBrk"),
                    autoDnd = it.optBoolean("dnd"),
                    endsAtMs = it.optLong("end", 0L),
                )
            } ?: FocusConfig(),
            grayscale = gray?.let {
                GrayscaleConfig(
                    enabled = it.optBoolean("on"),
                    packages = decodeSet(it.optJSONArray("pkgs")),
                    scheduleEnabled = it.optBoolean("schOn"),
                    schedule = decodeWindow(it.optJSONObject("sch"), TimeWindow(21 * 60, 7 * 60)),
                )
            } ?: GrayscaleConfig(),
            mindfulMessage = mindful?.let {
                MindfulMessageConfig(
                    enabled = it.optBoolean("on"),
                    packages = decodeSet(it.optJSONArray("pkgs")),
                    template = it.optString("tpl", MindfulMessageConfig().template),
                    textSizeSp = it.optInt("txtSp", 14).coerceIn(8, 28),
                    textColor = it.optString("txtCol", "#FFFFFF"),
                    textOpacity = it.optInt("txtOp", 100).coerceIn(0, 100),
                    bgColor = it.optString("bgCol", "#000000"),
                    bgOpacity = it.optInt("bgOp", 37).coerceIn(0, 100),
                    positionX = it.optDouble("posX", 0.5).toFloat().coerceIn(0f, 1f),
                    positionY = it.optDouble("posY", 0.05).toFloat().coerceIn(0f, 1f),
                )
            } ?: MindfulMessageConfig(),
            uiHider = uiHider?.let {
                UiHiderConfig(
                    enabled = it.optBoolean("on"),
                    enabledPresetIds = decodeSet(it.optJSONArray("presets")),
                )
            } ?: UiHiderConfig(),
            autoDnd = dnd?.let {
                AutoDndConfig(
                    enabled = it.optBoolean("on"),
                    schedule = decodeWindow(it.optJSONObject("sch"), TimeWindow(22 * 60, 7 * 60)),
                )
            } ?: AutoDndConfig(),
            scheduledNotifs = notif?.let {
                ScheduledNotifsConfig(
                    enabled = it.optBoolean("on"),
                    deliveryMinutes = decodeIntList(it.optJSONArray("times"), ScheduledNotifsConfig().deliveryMinutes),
                    allowedPackages = decodeSet(it.optJSONArray("allow")),
                    allowPriorityConversations = it.optBoolean("prio", true),
                )
            } ?: ScheduledNotifsConfig(),
            nudges = nudge?.let {
                NudgesConfig(
                    enabled = it.optBoolean("on"),
                    intensity = runCatching { NudgeIntensity.valueOf(it.optString("int")) }
                        .getOrDefault(NudgeIntensity.BALANCED),
                    lateNightEnabled = it.optBoolean("night", true),
                    bedtimeMinutes = it.optInt("bed", 23 * 60).coerceIn(0, 1439),
                    reason = it.optString("reason", ""),
                )
            } ?: NudgesConfig(),
            sipStretch = sip?.let {
                SipStretchConfig(
                    enabled = it.optBoolean("on"),
                    packages = decodeSet(it.optJSONArray("pkgs")),
                    usageMinutes = it.optInt("use", 30).coerceIn(5, 180),
                    breakMinutes = it.optInt("brk", 3).coerceIn(1, 30),
                    breakEndsAtMs = it.optLong("end", 0L),
                )
            } ?: SipStretchConfig(),
            usageArtId = o.optString("artId", ""),
            usageArtMotion = o.optString("artMotion", "auto"),
            usageIgnoredPackages = decodeSet(o.optJSONArray("ignoredUsage")),
        )
    }
}

