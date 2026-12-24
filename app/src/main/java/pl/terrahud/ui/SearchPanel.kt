package pl.terrahud.ui

import android.content.Context
import android.graphics.Color
import android.text.Editable
import android.text.SpannableString
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import pl.terrahud.R
import pl.terrahud.app.SceneEngine
import pl.terrahud.data.SearchRepository
import pl.terrahud.geo.ObserverFrame
import pl.terrahud.search.Query
import pl.terrahud.search.Ranked
import pl.terrahud.search.SearchItem
import pl.terrahud.search.SearchText
import kotlin.coroutines.cancellation.CancellationException

/**
 * Panel wyszukiwania. Wyniki z pobranej mapy pojawiają się od razu (także offline), a po krótkiej
 * pauzie w pisaniu dochodzą wyniki z sieci. Każde kolejne słowo zawęża listę.
 */
class SearchPanel(
    private val activity: AppCompatActivity,
    private val engine: SceneEngine,
    /** [lat, lon] obserwatora; NaN = brak pozycji. */
    private val observer: () -> DoubleArray,
    private val hasPin: () -> Boolean,
    private val onPick: (SearchItem) -> Unit,
    private val onRemovePin: () -> Unit
) {
    private val root: View = activity.findViewById(R.id.searchPanel)
    private val input: EditText = activity.findViewById(R.id.searchInput)
    private val status: TextView = activity.findViewById(R.id.searchStatus)
    private val list: ListView = activity.findViewById(R.id.searchResults)
    private val btnRemove: Button = activity.findViewById(R.id.btnSearchRemove)
    private val repo = SearchRepository()
    private val prefs = PreferenceManager.getDefaultSharedPreferences(activity)

    /** Wszystko, co przyszło z sieci od otwarcia panelu – przy zawężaniu nie trzeba pytać ponownie. */
    private val pool = LinkedHashSet<SearchItem>()
    private val asked = HashSet<String>()
    private var local: List<SearchItem> = emptyList()
    private var job: Job? = null
    private val adapter = Adapter(activity)

    val isOpen: Boolean get() = root.visibility == View.VISIBLE

    init {
        list.adapter = adapter
        list.setOnItemClickListener { _, _, pos, _ -> adapter.getItem(pos)?.let { pick(it) } }
        activity.findViewById<Button>(R.id.btnSearchClose).setOnClickListener { close() }
        btnRemove.setOnClickListener { onRemovePin(); close() }
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { if (isOpen) search(submit = false) }
        })
        input.setOnEditorActionListener { _, id, _ ->
            if (id == EditorInfo.IME_ACTION_SEARCH) { search(submit = true); hideKeyboard(); true } else false
        }
        // klawiatura zasłania pół ekranu w poziomie: lista kończy się nad nią
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, ins ->
            val ime = ins.getInsets(WindowInsetsCompat.Type.ime())
            val cut = ins.getInsets(WindowInsetsCompat.Type.displayCutout())
            v.setPadding(cut.left, 0, cut.right, ime.bottom)
            ins
        }
    }

    fun open() {
        root.visibility = View.VISIBLE
        btnRemove.visibility = if (hasPin()) View.VISIBLE else View.GONE
        pool.clear()
        asked.clear()
        input.setText("")
        showRecent()
        input.requestFocus()
        (activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
        activity.lifecycleScope.launch {
            local = withContext(Dispatchers.Default) { engine.searchItems() }
            if (isOpen && input.text.isNotEmpty()) search(submit = false)
        }
    }

    fun close() {
        job?.cancel()
        hideKeyboard()
        root.visibility = View.GONE
    }

    private fun hideKeyboard() {
        (activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(input.windowToken, 0)
    }

    private fun search(submit: Boolean) {
        job?.cancel()
        val raw = input.text.toString()
        if (raw.isBlank()) { showRecent(); return }
        val o = observer()
        job = activity.lifecycleScope.launch {
            var q = withContext(Dispatchers.Default) { SearchText.parse(raw, engine.allPlaces(), o[0], o[1]) }
            if (!q.isUseful) return@launch
            var r = show(q, o)
            if (raw.trim().length < 3) { status.setText(R.string.search_hint_more); return@launch }
            if (!submit) delay(450)
            status.setText(R.string.search_online)
            var failed = 0
            suspend fun net(key: String, f: suspend () -> List<SearchItem>) {
                if (key in asked) return
                try {
                    val got = f()
                    pool.addAll(got)
                    asked.add(key)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) { failed++ }
            }
            if (q.place == null && q.placeGuess.isNotEmpty()) {
                val p = try { repo.findPlace(q.placeGuess, o[0], o[1]) } catch (e: CancellationException) { throw e } catch (_: Exception) { failed++; null }
                if (p != null) q = q.copy(place = p)
            }
            val area = q.place?.name ?: ""
            net("p|$area|${q.core}|${q.tokens}") { repo.suggest(q, o[0], o[1]) }
            r = show(q, o)
            // podpowiedzi nie mają wszystkiego: pobierz komplet, gdy brak pełnego trafienia albo na żądanie
            if (submit || !r.complete || r.items.none { it.placeRank == 0 }) {
                status.setText(R.string.search_deep)
                if (!submit) delay(700)
                net("o|$area|${SearchText.mainWord(q)}|${q.category?.label}") { repo.nearby(q, o[0], o[1]) }
                r = show(q, o)
            }
            status.text = when {
                failed > 0 && r.items.isEmpty() -> activity.getString(R.string.search_offline)
                r.items.isEmpty() -> activity.getString(R.string.search_none)
                !r.complete -> activity.getString(R.string.search_partial)
                failed > 0 -> activity.getString(R.string.search_offline_some, r.items.size)
                else -> activity.getString(R.string.search_count, r.items.size)
            }
        }
    }

    private suspend fun show(q: Query, o: DoubleArray): Ranked {
        val net = pool.toList()
        val r = withContext(Dispatchers.Default) { SearchText.rank(q, SearchText.merge(net + local), o[0], o[1]) }
        adapter.set(r.items, o)
        return r
    }

    private fun pick(it: SearchItem) {
        val old = recent().filter { r -> r.title != it.title || r.address != it.address }
        prefs.edit().putString(RECENT, (listOf(it) + old).take(12).joinToString("\n") { r -> r.encode() }).apply()
        close()
        onPick(it)
    }

    private fun recent(): List<SearchItem> =
        (prefs.getString(RECENT, "") ?: "").split('\n').mapNotNull { SearchItem.decode(it) }

    private fun showRecent() {
        val r = recent()
        adapter.set(r, observer())
        status.setText(if (r.isEmpty()) R.string.search_example else R.string.search_recent)
    }

    private class Adapter(ctx: Context) : ArrayAdapter<SearchItem>(ctx, R.layout.item_search) {
        private var frame: ObserverFrame? = null

        fun set(items: List<SearchItem>, o: DoubleArray) {
            frame = if (o[0].isNaN()) null else ObserverFrame(o[0], o[1], 0.0)
            setNotifyOnChange(false)
            clear()
            addAll(items)
            notifyDataSetChanged()
        }

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val v = super.getView(position, convertView, parent) as TextView
            val i = getItem(position) ?: return v
            val addr = if (i.name.isEmpty()) "" else i.address
            val inv = frame?.inverse(i.lat, i.lon)
            val sub = listOf(i.kind, addr, i.city, if (inv == null) "" else HudView.fmtDist(inv[0]) + " " + HudView.compass(inv[1]))
                .filter { it.isNotEmpty() && it != i.title }.joinToString(" · ")
            val s = SpannableString(i.title + "\n" + sub)
            s.setSpan(ForegroundColorSpan(Color.rgb(160, 200, 160)), i.title.length, s.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            s.setSpan(RelativeSizeSpan(0.86f), i.title.length, s.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            v.text = s
            return v
        }
    }

    private companion object { const val RECENT = "search_recent" }
}
