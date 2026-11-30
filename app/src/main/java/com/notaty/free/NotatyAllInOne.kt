package com.notaty.free

import android.Manifest
import android.content.Context
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.navigation.NavType
import androidx.navigation.compose.*
import androidx.navigation.navArgument
import androidx.room.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

@Entity(tableName = "notes")
data class NoteEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val content: String,
    val summary: String,
    val keyPointsJson: String = "[]",
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "flashcards")
data class FlashcardEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val noteId: Long,
    val front: String,
    val back: String
)

@Dao
interface NotatyDao {
    @Query("SELECT * FROM notes ORDER BY createdAt DESC")
    fun observeNotes(): Flow<List<NoteEntity>>

    @Query("SELECT * FROM notes WHERE id = :id")
    fun observeNote(id: Long): Flow<NoteEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertNote(note: NoteEntity): Long

    @Query("SELECT * FROM flashcards WHERE noteId = :noteId")
    fun observeFlashcards(noteId: Long): Flow<List<FlashcardEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFlashcards(cards: List<FlashcardEntity>)
}

@Database(entities = [NoteEntity::class, FlashcardEntity::class], version = 1, exportSchema = false)
abstract class NotatyDb : RoomDatabase() {
    abstract fun dao(): NotatyDao

    companion object {
        @Volatile private var instance: NotatyDb? = null
        fun get(ctx: Context): NotatyDb = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(ctx.applicationContext, NotatyDb::class.java, "notaty_free.db")
                .build().also { instance = it }
        }
    }
}

object LocalNoteOrganizer {
    fun summarize(text: String): Pair<String, List<String>> {
        val parts = text.split(Regex("[.!؟?\\n]+")).map { it.trim() }.filter { it.length > 6 }
        val summary = if (parts.isNotEmpty()) parts.take(2).joinToString(" ") else text.take(180)
        val points = if (parts.isNotEmpty()) parts.take(5) else listOf(text.take(120))
        return summary to points
    }

    fun makeFlashcards(noteId: Long, points: List<String>): List<FlashcardEntity> {
        return points.mapIndexed { idx, p ->
            FlashcardEntity(
                noteId = noteId,
                front = "سؤال مراجعة (${idx + 1}): ما الفكرة الرئيسية في هذه الجملة؟\n«${p.take(45)}...»",
                back = p
            )
        }
    }
}

@Composable
fun NotatyTheme(dark: Boolean, content: @Composable () -> Unit) {
    val scheme = if (dark) {
        darkColorScheme(primary = Color(0xFF53DBC9), background = Color(0xFF0E1513), surface = Color(0xFF161D1B))
    } else {
        lightColorScheme(primary = Color(0xFF006A60), background = Color(0xFFF4FBF8), surface = Color(0xFFFFFFFF))
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dao = NotatyDb.get(this).dao()

        setContent {
            var isArabic by remember { mutableStateOf(true) }
            var isDark by remember { mutableStateOf(false) }

            val permLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestMultiplePermissions()
            ) {}
            LaunchedEffect(Unit) {
                val perms = mutableListOf(Manifest.permission.RECORD_AUDIO)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    perms.add(Manifest.permission.POST_NOTIFICATIONS)
                }
                permLauncher.launch(perms.toTypedArray())
            }

            CompositionLocalProvider(LocalLayoutDirection provides if (isArabic) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                NotatyTheme(dark = isDark) {
                    val nav = rememberNavController()
                    NavHost(navController = nav, startDestination = "home") {
                        composable("home") {
                            HomeScreen(
                                dao = dao,
                                isArabic = isArabic,
                                onToggleLang = { isArabic = !isArabic },
                                onToggleTheme = { isDark = !isDark },
                                onOpenNote = { id -> nav.navigate("detail/$id") }
                            )
                        }
                        composable(
                            route = "detail/{id}",
                            arguments = listOf(navArgument("id") { type = NavType.LongType })
                        ) { back ->
                            val id = back.arguments?.getLong("id") ?: return@composable
                            NoteDetailScreen(dao = dao, noteId = id, isArabic = isArabic)
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    dao: NotatyDao,
    isArabic: Boolean,
    onToggleLang: () -> Unit,
    onToggleTheme: () -> Unit,
    onOpenNote: (Long) -> Unit
) {
    val notes by dao.observeNotes().collectAsState(initial = emptyList())
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var showDialog by remember { mutableStateOf(false) }
    var title by remember { mutableStateOf("") }
    var body by remember { mutableStateOf("") }

    val filtered = remember(notes, query) {
        if (query.isBlank()) notes
        else notes.filter { it.title.contains(query, true) || it.content.contains(query, true) }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (isArabic) "نوتاتي فري (أوفلاين)" else "Notaty Free (Offline)", fontWeight = FontWeight.Bold) },
                actions = {
                    IconButton(onClick = onToggleTheme) { Icon(Icons.Default.DarkMode, contentDescription = null) }
                    TextButton(onClick = onToggleLang) { Text(if (isArabic) "EN" else "عربي") }
                }
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { showDialog = true }) {
                Icon(Icons.Default.Add, contentDescription = null)
            }
        }
    ) { pad ->
        Column(modifier = Modifier.padding(pad).padding(16.dp).fillMaxSize()) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                placeholder = { Text(if (isArabic) "ابحث في ملاحظاتك..." else "Search notes...") },
                singleLine = true
            )
            Spacer(Modifier.height(12.dp))
            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(filtered, key = { it.id }) { note ->
                    Card(modifier = Modifier.fillMaxWidth().clickable { onOpenNote(note.id) }) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Text(note.title, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                            if (note.summary.isNotBlank()) {
                                Spacer(Modifier.height(4.dp))
                                Text(note.summary, maxLines = 2, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
            }
        }
    }

    if (showDialog) {
        AlertDialog(
            onDismissRequest = { showDialog = false },
            title = { Text(if (isArabic) "ملاحظة جديدة" else "New Note") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text(if (isArabic) "العنوان" else "Title") })
                    OutlinedTextField(value = body, onValueChange = { body = it }, label = { Text(if (isArabic) "نص المحاضرة أو الملاحظة" else "Lecture / Note Text") }, minLines = 4)
                }
            },
            confirmButton = {
                Button(onClick = {
                    if (body.isNotBlank()) {
                        scope.launch {
                            val (sum, pts) = LocalNoteOrganizer.summarize(body)
                            val id = dao.insertNote(
                                NoteEntity(
                                    title = title.ifBlank { if (isArabic) "محاضرة جديدة" else "Untitled Note" },
                                    content = body,
                                    summary = sum,
                                    keyPointsJson = JSONArray(pts).toString()
                                )
                            )
                            dao.insertFlashcards(LocalNoteOrganizer.makeFlashcards(id, pts))
                            title = ""
                            body = ""
                            showDialog = false
                            onOpenNote(id)
                        }
                    }
                }) { Text(if (isArabic) "حفظ وتحليل" else "Save") }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NoteDetailScreen(dao: NotatyDao, noteId: Long, isArabic: Boolean) {
    val note by dao.observeNote(noteId).collectAsState(initial = null)
    val cards by dao.observeFlashcards(noteId).collectAsState(initial = emptyList())
    var cardIdx by remember { mutableIntStateOf(0) }
    var showAnswer by remember { mutableStateOf(false) }

    val current = note ?: return
    val pts = remember(current.keyPointsJson) {
        val arr = JSONArray(current.keyPointsJson)
        (0 until arr.length()).map { arr.getString(it) }
    }

    Scaffold(topBar = { TopAppBar(title = { Text(current.title) }) }) { pad ->
        Column(
            modifier = Modifier.padding(pad).padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(if (isArabic) "الملخص الذكي" else "Smart Summary", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
            Text(current.summary)

            Text(if (isArabic) "النقاط الرئيسية" else "Key Points", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
            pts.forEach { Text("• $it") }

            Text(if (isArabic) "النص الكامل" else "Full Content", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
            Text(current.content)

            if (cards.isNotEmpty()) {
                val c = cards[cardIdx % cards.size]
                HorizontalDivider()
                Text(if (isArabic) "بطاقات المراجعة" else "Flashcards", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                Card(
                    modifier = Modifier.fillMaxWidth().clickable { showAnswer = !showAnswer }
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(if (showAnswer) c.back else c.front, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            if (isArabic) "اضغط لقلب البطاقة" else "Tap to flip",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
                Button(onClick = {
                    cardIdx = (cardIdx + 1) % cards.size
                    showAnswer = false
                }) {
                    Text(if (isArabic) "البطاقة التالية" else "Next Card")
                }
            }
        }
    }
}
