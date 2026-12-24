package ma.marqicci.daybook

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*
import org.json.JSONObject
import java.util.Locale

private val researchModes = linkedMapOf("auto" to "Auto", "works" to "Works",
    "datasets" to "Datasets", "both" to "Both")

@OptIn(ExperimentalLayoutApi::class)
@Composable fun ResearchModes(selected: String, choose: (String) -> Unit) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        researchModes.forEach { (key,label) ->
            FilterChip(selected=selected==key, onClick={choose(key)}, label={ Text(label) })
        }
    }
    Caption(when(selected) {
        "works" -> "Search Crossref for publications."
        "datasets" -> "Search DataCite for datasets."
        "both" -> "Search Crossref and DataCite in parallel."
        else -> "Start with Crossref, or DataCite for data requests. Try the other if empty."
    })
}

fun referenceDetails(ref: JSONObject) = listOf("by","year","kind","source")
    .map { ref.optString(it) }.filter { it.isNotBlank() }.joinToString(" · ")

fun referenceKey(ref: JSONObject) = identity(ref.getString("doi").lowercase(Locale.ROOT))

@OptIn(ExperimentalLayoutApi::class)
@Composable fun ReadingCard(b: Book, date: String, ref: JSONObject, inJournal: Boolean = false) {
    val id=referenceKey(ref)
    val entry=LocalPages.current.firstOrNull { it.shelf=="reference" && it.day==date && it.item==id }
    CardBox {
        Text(ref.getString("title"), color=ink, fontSize=19.sp, lineHeight=24.sp, fontFamily=FontFamily.Serif)
        Caption(referenceDetails(ref))
        val url=ref.optString("url")
        if (inJournal) {
            Caption("DOI " + ref.getString("doi"))
            ref.optString("retrieved").takeIf { it.isNotBlank() }?.let { Caption("Retrieved " + it.take(10)) }
        }
        FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            if (url.startsWith("https://doi.org/")) Web("Open DOI",url)
            if (inJournal && entry!=null) {
                var confirm by remember(id) { mutableStateOf(false) }
                Action("Remove"){ confirm=true }
                if (confirm) AlertDialog(onDismissRequest={confirm=false},
                    title={Heading("Remove from this entry?")},text={Body(ref.getString("title"))},
                    confirmButton={Action("Remove reference"){ b.remove(entry); confirm=false }},
                    dismissButton={Action("Keep"){ confirm=false }})
            } else {
                TextButton(enabled=entry==null,onClick={ b.put("reference",date,id,ref.toString()) },
                    colors=ButtonDefaults.textButtonColors(disabledContentColor=leaf)) {
                    Mark(if(entry==null) R.drawable.ic_plus else R.drawable.ic_check,Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(if(entry==null) "Add to entry" else "In entry")
                }
            }
        }
    }
}

fun readingMatches(rows: List<Page>, topic: String, shown: Set<String> = emptySet()): List<JSONObject> {
    val words=topic.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
    return rows.asSequence().filter { it.shelf=="reference" }
        .sortedByDescending { it.day }.map { JSONObject(it.body) }
        .filterNot { referenceKey(it) in shown }.distinctBy(::referenceKey).filter { item ->
            val search=item.optString("title")+" "+referenceDetails(item)+" "+item.optString("doi")
            words.all { search.contains(it, ignoreCase=true) }
        }.take(8).toList()
}

fun registrySummary(step: JSONObject): String {
    val status = step.optString("status")
    val count = if (status in listOf("live", "cached", "stale")) "${step.optInt("count")} found" else ""
    return listOf(step.optString("source"), status, count, step.optString("retrieved").take(10))
        .filter(String::isNotBlank).joinToString(" · ")
}

@Composable fun ResearchSheet(b: Book, date: String, seed: String, close: () -> Unit) {
    val pages=LocalPages.current
    val scope=rememberCoroutineScope()
    val connected=!b.connection.getString("url","").isNullOrBlank()
    var topic by rememberSaveable { mutableStateOf(seed.take(200)) }
    var mode by rememberSaveable { mutableStateOf(b.get("meta","","researchMode","auto")) }
    var running by remember { mutableStateOf(false) }
    var response by remember { mutableStateOf<JSONObject?>(null) }
    var error by remember { mutableStateOf("") }
    val hits=remember(response) { response?.arr("results")?.objects().orEmpty() }
    val local=remember(pages,topic,hits) { readingMatches(pages,topic,hits.map(::referenceKey).toSet()) }
    val valid=topic.trim().length in 2..200 && topic.any(Char::isLetterOrDigit)
    fun reset() { response=null; error="" }
    val scroll=rememberScrollState()
    val report=response
    LaunchedEffect(report) { scroll.scrollTo(0) }
    Sheet("Research",close,closeLabel="Close",scroll=scroll) {
        val readingListFocus=remember { FocusRequester() }
        val keyboard=LocalSoftwareKeyboardController.current
        fun finishTyping() {
            // Clearing focus alone can put it back on the first input on Oreo.
            // Keep a non-editable target in the dialog across result changes.
            readingListFocus.requestFocus()
            keyboard?.hide()
        }
        Box(Modifier.focusRequester(readingListFocus).focusable()) {
            Eyebrow("Reading list · $date",leaf)
        }
        if(report==null) {
            OutlinedTextField(value=topic,onValueChange={if(it.length<=200){topic=it;reset()}},
                enabled=!running, modifier=Modifier.fillMaxWidth(),label={Text("Topic or author")},
                shape=RoundedCornerShape(14.dp),
                keyboardOptions=KeyboardOptions(imeAction=ImeAction.Done),
                keyboardActions=KeyboardActions(onDone={ finishTyping() }),
                maxLines=4,supportingText={Text("${topic.length} / 200")})
            if(seed.length>200 && topic==seed.take(200)) Caption("Only the first 200 characters are shown. Edit before searching.")
        }
        if(connected && report==null) {
            if(!running) {
                ResearchModes(mode){mode=it;reset()}
                Caption("Search sends the text above through your server to the selected registries. The rest of your entry stays on this device.")
                Button(enabled=valid,onClick={
                    finishTyping()
                    val query=topic.trim()
                    val choice=mode
                    reset()
                    running=true
                    scope.launch {
                        try {
                            val report=withContext(Dispatchers.IO){Api.research(b,query,choice)}
                            // Validate the minimum shape before a response can reach the notebook.
                            val steps=report.getJSONArray("steps").objects()
                            report.getJSONArray("results").objects().forEach { ref ->
                                require(ref.getString("doi").isNotBlank() && ref.getString("title").isNotBlank())
                                require(ref.getString("url").startsWith("https://doi.org/"))
                                val step=steps.first { it.getString("source")==ref.getString("source") }
                                ref.put("retrieved",step.optString("retrieved"))
                            }
                            response=report
                        } catch(cancelled: CancellationException) { throw cancelled }
                        catch(failure: Exception) {
                            error=when {
                                failure.message?.contains("401")==true -> "Check your app token in Schedule."
                                failure.message?.contains("404")==true -> "Research needs Marqicci server 0.5 or later."
                                else -> "Couldn’t reach the research service. Check your connection and try again."
                            }
                        } finally { running=false }
                    }
                }) { Text(if(error.isNotBlank()) "Search again" else "Search online") }
            } else {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Caption("Checking registries and matching DOIs…")
            }
        } else if(!connected) Caption("Searching this device. For online search, open Schedule → Server connection.")
        if(error.isNotBlank()) Text(error,color=MaterialTheme.colorScheme.error)
        if(report!=null) {
            Surface(color=MaterialTheme.colorScheme.primaryContainer,shape=RoundedCornerShape(16.dp)) {
                Column(Modifier.fillMaxWidth().padding(horizontal=14.dp,vertical=10.dp),
                    verticalArrangement=Arrangement.spacedBy(4.dp)) {
                    Text(topic.trim(),fontSize=20.sp,lineHeight=25.sp,fontFamily=FontFamily.Serif,color=ink)
                    if(report.optBoolean("fallback")) Caption("Tried a second registry.")
                    report.arr("steps").objects().forEach { step -> Caption(registrySummary(step)) }
                    Action("Edit search"){reset()}
                }
            }
            val incomplete=report.optBoolean("degraded")
            if(hits.isEmpty()) {
                Caption(if(incomplete) "Search incomplete. Try again later or choose another registry."
                    else "No online matches. Try a shorter topic or a different source.")
            } else {
                if(incomplete) Caption("Coverage incomplete. Check source status and retrieval dates.")
                Caption("Ranked by title and author matches. Open the original to check the evidence.")
                hits.forEach { ref -> key(referenceKey(ref)) { ReadingCard(b,date,ref) } }
            }
        }
        if(local.isNotEmpty()) {
            Eyebrow("Saved on this device")
            local.forEach { ref -> key("local",referenceKey(ref)) { ReadingCard(b,date,ref) } }
        } else if(!running && report==null) Caption("No saved references match this search.")
    }
}
