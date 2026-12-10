package com.hellfire.ass.ui.library

import androidx.compose.ui.res.stringResource
import com.hellfire.ass.R

import android.graphics.Bitmap
import android.util.LruCache
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.Image
import com.hellfire.ass.library.*
import com.hellfire.ass.media.FolderImport
import com.hellfire.ass.media.MediaItem
import com.hellfire.ass.ui.*
import com.hellfire.ass.ui.components.*
import com.hellfire.ass.ui.theme.Hf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import com.hellfire.ass.HellFireApp
import com.hellfire.ass.intelligence.ContentEngine
import com.hellfire.ass.intelligence.IntelligenceWork

private val thumbs = object : LruCache<String, Bitmap>(12 * 1024 * 1024) {
    override fun sizeOf(key: String, value: Bitmap) = value.byteCount.coerceAtLeast(1)
}

@Composable
fun LibraryPage(route: Route) {
    val env = LocalEnv.current
    val nav = LocalNav.current
    val app = env.app
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val args = remember(route.arg) { LibraryRoutes.args(route.arg) }
    var mode by rememberSaveable { mutableStateOf("browse") }
    var kind by rememberSaveable { mutableStateOf(args["kind"].orEmpty()) }
    var sort by rememberSaveable { mutableStateOf(LibrarySort.NEWEST.name) }
    var favoritesOnly by rememberSaveable { mutableStateOf(false) }
    var grid by rememberSaveable { mutableStateOf(true) }
    var selecting by rememberSaveable { mutableStateOf(false) }
    var selected by remember { mutableStateOf(setOf<String>()) }
    var rows by remember { mutableStateOf<List<MediaItem>>(emptyList()) }
    var statuses by remember { mutableStateOf<Map<String, ItemStatus>>(emptyMap()) }
    var access by remember { mutableStateOf(LibraryAccess.read(context)) }
    var note by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var offset by remember { mutableIntStateOf(0) }
    var action by remember { mutableStateOf<String?>(null) }
    var draft by remember { mutableStateOf("") }
    var nameFilter by remember { mutableStateOf("") }
    var tagFilter by remember { mutableStateOf("") }
    var folders by remember { mutableStateOf(FolderImport.libraryTrees(app)) }
    var reloadToken by remember { mutableIntStateOf(0) }
    val categoryId = args["category"]?.ifBlank { null }
    val collectionId = args["collection"]?.ifBlank { null }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        access = LibraryAccess.read(context)
    }
    val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val saved = runCatching { withContext(Dispatchers.IO) { FolderImport.addLibraryTree(app, uri) } }
            note = if (saved.isSuccess) "Folder added. Files stay where they are and are not synced." else "Could not keep permission for that folder."
            if (saved.isSuccess) { folders = FolderImport.libraryTrees(app); scan(app) { note = it } }
        }
    }
    LaunchedEffect(Unit) {
        when {
            nav.consume("collections") -> mode = "collections"
            nav.consume("categories") -> mode = "categories"
            nav.consume("duplicates") -> mode = "duplicates"
        }
        withContext(Dispatchers.IO) { runCatching { LibraryOrganize.seedDefaults(app.database.library(), System.currentTimeMillis()) } }
    }
    fun reload() { reloadToken++ }
    LaunchedEffect(kind, sort, favoritesOnly, categoryId, collectionId, offset, mode, nameFilter, tagFilter, reloadToken) {
        if (mode == "browse") {
            val page = withContext(Dispatchers.IO) {
                app.database.library().queryItems(LibraryQuery.sql(LibraryFilter(
                    kinds = if (kind.isBlank()) listOf(ContentKind.IMAGE.name, ContentKind.VIDEO.name, ContentKind.AUDIO.name) else listOf(kind),
                    favoritesOnly = favoritesOnly, categoryId = categoryId, collectionId = collectionId, nameContains = nameFilter, tag = tagFilter.ifBlank { null },
                    sort = runCatching { LibrarySort.valueOf(sort) }.getOrDefault(LibrarySort.NEWEST),
                    limit = 60, offset = offset,
                )))
            }
            rows = if (offset == 0) page else (rows.take(offset) + page).distinctBy { it.id }
            statuses = withContext(Dispatchers.IO) { runCatching { LibraryStatus.load(app, rows) }.getOrDefault(emptyMap()) }
        }
    }
    val title = when {
        kind == ContentKind.IMAGE.name -> stringResource(R.string.ui_pictures)
        kind == ContentKind.VIDEO.name -> stringResource(R.string.ui_videos)
        kind == ContentKind.AUDIO.name -> stringResource(R.string.ui_audio)
        mode == "collections" -> stringResource(R.string.ui_collections)
        mode == "categories" -> stringResource(R.string.ui_categories)
        mode == "duplicates" -> stringResource(R.string.ui_duplicates)
        else -> stringResource(R.string.ui_library)
    }
    Column(Modifier.fillMaxSize().padding(horizontal = ScreenPadding, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        PushedTopBar(title, { nav.pop() }, breadcrumb = "Library")
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HfChip(stringResource(R.string.ui_intel_search), { nav.push(LibraryRoutes.search()) })
            HfChip(stringResource(R.string.ui_intel_queue), { nav.push(LibraryRoutes.processingQueue()) })
            HfChip(stringResource(R.string.ui_media_settings), { nav.push(LibraryRoutes.mediaSettings()) })
            HfChip(stringResource(R.string.ui_all), { kind = ""; offset = 0; mode = "browse" })
            HfChip(stringResource(R.string.ui_pictures), { kind = ContentKind.IMAGE.name; offset = 0; mode = "browse" })
            HfChip(stringResource(R.string.ui_videos), { kind = ContentKind.VIDEO.name; offset = 0; mode = "browse" })
            HfChip(stringResource(R.string.ui_audio), { kind = ContentKind.AUDIO.name; offset = 0; mode = "browse" })
            HfChip(stringResource(R.string.ui_collections), { mode = "collections" })
            HfChip(stringResource(R.string.ui_categories), { mode = "categories" })
            HfChip(stringResource(R.string.ui_duplicates), { mode = "duplicates" })
        }
        if (mode == "browse") {
            HfTextField(nameFilter, { nameFilter = it; offset = 0 }, stringResource(R.string.ui_file_name))
            HfTextField(tagFilter, { tagFilter = it; offset = 0 }, stringResource(R.string.ui_tag))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HfChip(stringResource(R.string.ui_date_taken), { sort = LibrarySort.TAKEN.name; offset = 0 })
                HfChip(stringResource(R.string.ui_date_modified), { sort = LibrarySort.MODIFIED.name; offset = 0 })
                HfChip(stringResource(R.string.ui_newest), { sort = LibrarySort.NEWEST.name; offset = 0 })
                HfChip(stringResource(R.string.ui_name), { sort = LibrarySort.NAME.name; offset = 0 })
                HfChip(stringResource(R.string.ui_size), { sort = LibrarySort.SIZE.name; offset = 0 })
                HfChip(stringResource(R.string.ui_recently_played), { sort = LibrarySort.RECENTLY_PLAYED.name; offset = 0 })
                HfChip(stringResource(R.string.ui_favorites), { favoritesOnly = !favoritesOnly; offset = 0 })
                HfChip(if (grid) stringResource(R.string.ui_list) else stringResource(R.string.ui_grid), { grid = !grid })
                HfChip(stringResource(R.string.ui_select), { selecting = !selecting; if (!selecting) selected = emptySet() })
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SecondaryButton(stringResource(R.string.ui_scan), { scope.launch { busy = true; scan(app) { note = it }; busy = false } }, enabled = !busy)
                SecondaryButton(stringResource(R.string.ui_add_folder), { folder.launch(null) })
                if (LibraryAccess.missing(context).isNotEmpty()) SecondaryButton(stringResource(R.string.ui_media_access_needed), { permission.launch(LibraryAccess.missing(context)) })
            }
            folders.forEach { tree ->
                ListRow(tree.substringAfterLast('/'), subtitle = stringResource(R.string.ui_selected_folder), trailing = {
                    SecondaryButton(stringResource(R.string.ui_remove_folder), { scope.launch {
                        withContext(Dispatchers.IO) { LibraryIndex.removeTree(app, tree) }
                        folders = FolderImport.libraryTrees(app); reload()
                    } })
                })
            }
            if (!access.images && !access.videos && !access.audio) Note(stringResource(R.string.ui_media_permission_is_not_granted_device))
            else if (access.partialVisual) Note(stringResource(R.string.ui_partial_media_access_only_items_you))
            note?.let { Note(it) }
            if (selecting && selected.isNotEmpty()) BulkBar(selected.size, { action = it }, { selected = emptySet(); selecting = false })
            action?.let { BulkAction(it, draft, { draft = it }, selected, { action = null; draft = ""; reload() }) { note = it } }
            if (rows.isEmpty()) Note(stringResource(R.string.ui_no_indexed_media_for_this_filter))
            else if (grid) LazyVerticalGrid(GridCells.Adaptive(108.dp), Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(rows, { it.id }) { item -> MediaCell(item, statuses[item.id], grid = true, selected = item.id in selected, selecting = selecting, onClick = {
                    if (selecting) selected = toggle(selected, item.id) else nav.push(LibraryRoutes.mediaDetail(item.id))
                }) }
            } else LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(rows, { it.id }) { item -> MediaCell(item, statuses[item.id], grid = false, selected = item.id in selected, selecting = selecting, onClick = {
                    if (selecting) selected = toggle(selected, item.id) else nav.push(LibraryRoutes.mediaDetail(item.id))
                }) }
            }
            if (rows.size >= 60 && rows.size % 60 == 0) SecondaryButton(stringResource(R.string.ui_load_more), { offset += 60 })
        } else {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when (mode) {
                    "categories" -> CategoryPane { note = it }
                    "collections" -> CollectionPane { note = it }
                    else -> DuplicatePane { note = it }
                }
            }
        }
    }
}

private fun toggle(selected: Set<String>, id: String) = if (id in selected) selected - id else selected + id

private suspend fun scan(app: HellFireApp, report: (String) -> Unit) {
    val result = runCatching { withContext(Dispatchers.IO) { LibraryIndex.scan(app) } }
    LibraryScanWork.runNow(app)
    report(result.fold(
        { "Scan finished. Added ${it.inserted}, changed ${it.changed}, missing ${it.missing}, revoked ${it.revoked}, moved ${it.moved}, hashed ${it.hashed}." +
            (if (it.partial) " Some folders or albums were only partly visible." else "") +
            (it.error?.let { error -> " $error" } ?: "") },
        { "Scan failed. Indexed rows were kept." },
    ))
}

@Composable
private fun BulkBar(count: Int, onAction: (String) -> Unit, onClear: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Note(stringResource(R.string.ui_selected_managed_sync_copies_originals, count))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HfChip(stringResource(R.string.ui_mark_favorite), { onAction("favorite") })
            HfChip(stringResource(R.string.ui_tags), { onAction("tag") })
            HfChip(stringResource(R.string.ui_assign), { onAction("category") })
            HfChip(stringResource(R.string.ui_exclude_category), { onAction("exclude") })
            HfChip(stringResource(R.string.ui_unassign_category), { onAction("unassign") })
            HfChip(stringResource(R.string.ui_add_to_collection), { onAction("collection") })
            HfChip(stringResource(R.string.ui_managed_sync), { onAction("sync") })
            HfChip(stringResource(R.string.ui_queue_processing), { onAction("queue") })
            HfChip(stringResource(R.string.ui_clear), onClear)
        }
    }
}

@Composable
private fun BulkAction(action: String, draft: String, onDraft: (String) -> Unit, selected: Set<String>, onDone: () -> Unit, note: (String) -> Unit) {
    val app = LocalEnv.current.app
    val scope = rememberCoroutineScope()
    var choices by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    LaunchedEffect(action) {
        choices = withContext(Dispatchers.IO) {
            when (action) {
                "category", "exclude", "unassign" -> app.database.library().categoriesNow().map { it.id to it.name }
                "collection" -> app.database.library().collectionsNow().map { it.id to "${it.kind}: ${it.name}" }
                else -> emptyList()
            }
        }
    }
    SectionCard(when (action) {
        "tag" -> stringResource(R.string.ui_tags)
        "category" -> stringResource(R.string.ui_assign)
        "exclude" -> "Exclude category"
        "unassign" -> "Unassign category"
        "collection" -> stringResource(R.string.ui_add_to_collection)
        "sync" -> stringResource(R.string.ui_managed_sync)
        "queue" -> stringResource(R.string.ui_queue_processing)
        else -> stringResource(R.string.ui_favorites)
    }) {
        if (action == "tag") HfTextField(draft, onDraft, stringResource(R.string.ui_tags))
        if (action == "sync") Note(stringResource(R.string.ui_this_copies_each_selected_original))
        choices.forEach { (id, label) -> ListRow(label, onClick = {
            scope.launch {
                withContext(Dispatchers.IO) {
                    selected.forEach { itemId ->
                        if (action == "exclude") LibraryOrganize.assign(app.database.library(), itemId, id, LinkState.EXCLUDED, System.currentTimeMillis())
                        if (action == "unassign") app.database.library().removeCategoryLink(itemId, id)
                        if (action == "category") LibraryOrganize.assign(app.database.library(), itemId, id, LinkState.ASSIGNED, System.currentTimeMillis())
                        if (action == "collection") app.database.library().addToCollection(id, itemId, System.currentTimeMillis())
                    }
                }
                note("Updated ${selected.size} items.")
                onDone()
            }
        }) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SecondaryButton(stringResource(R.string.ui_done), {
                scope.launch {
                    val message = withContext(Dispatchers.IO) { runBulk(app, action, selected, draft) }
                    note(message)
                    onDone()
                }
            })
            SecondaryButton(stringResource(R.string.ui_cancel), onDone)
        }
    }
}

private suspend fun runBulk(app: HellFireApp, action: String, selected: Set<String>, draft: String): String {
    val now = System.currentTimeMillis()
    var ok = 0
    var failed = 0
    selected.forEach { id ->
        val result = runCatching {
            when (action) {
                "favorite" -> app.database.library().setFavorite(id, true)
                "tag" -> LibraryOrganize.setTag(app.database.library(), id, draft, LinkState.ASSIGNED, now) ?: error("blank")
                "sync" -> app.media.promote(id, true)
                "queue" -> app.database.jobs().enqueue(ProcessingJob(UUID.randomUUID().toString(), ContentEngine.JOB, id, priority = JobPriority.USER_REQUESTED, createdAt = now, updatedAt = now))
            }
        }
        if (result.isSuccess) ok++ else failed++
    }
    return when (action) {
        "sync" -> "Copied $ok into managed storage and marked them for sync. $failed could not be copied. Upload is not confirmed."
        "queue" -> { IntelligenceWork.schedule(app); "Queued $ok for analysis. $failed were not queued. Nothing was sent." }
        else -> "Updated $ok. $failed failed."
    }
}

@Composable
private fun MediaCell(item: MediaItem, status: ItemStatus?, grid: Boolean, selected: Boolean, selecting: Boolean, onClick: () -> Unit) {
    val context = LocalContext.current
    val app = LocalEnv.current.app
    var bitmap by remember(item.id, item.modifiedAt) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(item.id, item.modifiedAt) {
        val key = item.id + ":" + item.modifiedAt
        thumbs.get(key)?.let { bitmap = it; return@LaunchedEffect }
        val loaded = withContext(Dispatchers.IO) { runCatching { LibraryMetadata.thumbnail(context, app, item) }.getOrNull() }
        if (loaded != null) { thumbs.put(key, loaded); bitmap = loaded }
    }
    val marks = listOfNotNull(
        if (item.favorite) "Favorite" else null,
        item.availability.takeIf { it != Availability.AVAILABLE.name },
        if (item.storage == StorageMode.EXTERNAL.name) stringResource(R.string.ui_indexed_only) else "Managed",
        status?.sync, status?.backup, status?.processing,
    )
    if (grid) Column(Modifier.clip(RoundedCornerShape(12.dp)).background(if (selected) Hf.colors.primaryContainer else Hf.colors.surface).clickable(onClick = onClick).padding(4.dp)) {
        if (bitmap != null) Image(bitmap!!.asImageBitmap(), item.name, Modifier.fillMaxWidth().height(96.dp).clip(RoundedCornerShape(8.dp)), contentScale = ContentScale.Crop)
        else Box(Modifier.fillMaxWidth().height(96.dp).clip(RoundedCornerShape(8.dp)).background(Hf.colors.fill), contentAlignment = Alignment.Center) { Text(item.contentKind.take(1), color = Hf.colors.muted) }
        Text(item.name, style = Hf.type.caption, color = Hf.colors.onSurface, maxLines = 1)
        if (selecting) Text(if (selected) "Selected" else "Tap to select", style = Hf.type.caption, color = Hf.colors.muted)
    } else ListRow(item.name, subtitle = marks.joinToString(" · "), tileText = item.contentKind.take(1), onClick = onClick)
}

@Composable
private fun CategoryPane(note: (String) -> Unit) {
    val app = LocalEnv.current.app
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    var categories by remember { mutableStateOf<List<MediaCategory>>(emptyList()) }
    var name by remember { mutableStateOf("") }
    var parent by remember { mutableStateOf<String?>(null) }
    var mergeFrom by remember { mutableStateOf<String?>(null) }
    fun load() { scope.launch { categories = withContext(Dispatchers.IO) { app.database.library().categoriesNow() } } }
    LaunchedEffect(Unit) { load() }
    Note(stringResource(R.string.ui_user_assignments_and_exclusions_are))
    HfTextField(name, { name = it }, stringResource(R.string.ui_new_category))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SecondaryButton(stringResource(R.string.ui_new_category), {
            scope.launch {
                val created = withContext(Dispatchers.IO) { LibraryOrganize.createCategory(app.database.library(), parent, name, false, System.currentTimeMillis()) }
                note(if (created == null) "Category name was empty or already used." else "Category saved.")
                name = ""; load()
            }
        })
        SecondaryButton(stringResource(R.string.ui_private), {
            scope.launch {
                val created = withContext(Dispatchers.IO) { LibraryOrganize.createCategory(app.database.library(), parent, name, true, System.currentTimeMillis()) }
                note(if (created == null) "Category name was empty or already used." else "Private category saved.")
                name = ""; load()
            }
        })
    }
    categories.filter { it.parentId == null }.forEach { root ->
        CategoryNode(root, categories, name, { parent = it }, { mergeFrom = it }, mergeFrom, { id ->
            nav.push(LibraryRoutes.library(categoryId = id))
        }, { load(); note(it) })
    }
}

@Composable
private fun CategoryNode(category: MediaCategory, all: List<MediaCategory>, draft: String, onParent: (String) -> Unit, onMergeFrom: (String) -> Unit, mergeFrom: String?, open: (String) -> Unit, done: (String) -> Unit) {
    val app = LocalEnv.current.app
    val scope = rememberCoroutineScope()
    ListCard {
        ListRow(category.name, subtitle = listOfNotNull(if (category.isPrivate) "Private" else null, category.policy, category.origin).joinToString(" · "), onClick = { open(category.id) })
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HfChip(stringResource(R.string.ui_assign), { onParent(category.id) })
            HfChip(stringResource(R.string.ui_rename), {
                scope.launch {
                    val ok = withContext(Dispatchers.IO) { LibraryOrganize.rename(app.database.library(), category.id, draft, System.currentTimeMillis()) }
                    done(if (ok) "Renamed." else "Could not rename. The name may already exist.")
                }
            })
            HfChip(stringResource(R.string.ui_private), {
                scope.launch {
                    withContext(Dispatchers.IO) { LibraryOrganize.setPrivate(app.database.library(), category.id, !category.isPrivate, System.currentTimeMillis()) }
                    done(if (category.isPrivate) "Category is no longer private." else "Category marked private.")
                }
            })
            HfChip(stringResource(R.string.ui_merge_into), { onMergeFrom(category.id) })
            if (mergeFrom != null && mergeFrom != category.id) HfChip(stringResource(R.string.ui_assign), {
                scope.launch {
                    val ok = withContext(Dispatchers.IO) { LibraryOrganize.merge(app.database.library(), mergeFrom, category.id, System.currentTimeMillis()) }
                    done(if (ok) "Merged. Existing user links were kept." else "Could not merge those categories.")
                }
            })
        }
    }
    all.filter { it.parentId == category.id }.forEach { child ->
        Box(Modifier.padding(start = 16.dp)) { CategoryNode(child, all, draft, onParent, onMergeFrom, mergeFrom, open, done) }
    }
}

@Composable
private fun CollectionPane(note: (String) -> Unit) {
    val app = LocalEnv.current.app
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var rows by remember { mutableStateOf<List<MediaCollection>>(emptyList()) }
    var openId by remember { mutableStateOf<String?>(null) }
    var members by remember { mutableStateOf<List<MediaItem>>(emptyList()) }
    fun load() { scope.launch { rows = withContext(Dispatchers.IO) { app.database.library().collectionsNow() } } }
    LaunchedEffect(Unit) { load() }
    LaunchedEffect(openId) { members = openId?.let { withContext(Dispatchers.IO) { app.database.library().membersNow(it) } } ?: emptyList() }
    HfTextField(name, { name = it }, stringResource(R.string.ui_collections))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(CollectionKind.ALBUM to R.string.ui_albums, CollectionKind.COLLECTION to R.string.ui_collections, CollectionKind.PLAYLIST to R.string.ui_playlists).forEach { (kind, label) ->
            SecondaryButton(stringResource(label), {
                scope.launch {
                    val created = withContext(Dispatchers.IO) { LibraryOrganize.createCollection(app.database.library(), name, kind, System.currentTimeMillis()) }
                    note(if (created == null) "Name was empty." else "Saved.")
                    name = ""; load()
                }
            })
        }
    }
    rows.forEach { row ->
        ListCard {
            ListRow(row.name, subtitle = row.kind, chevron = true, onClick = { nav.push(LibraryRoutes.library(collectionId = row.id)) })
            Row(Modifier.padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SecondaryButton(stringResource(R.string.ui_list), { openId = row.id })
                SecondaryButton(stringResource(R.string.ui_clear), {
                    scope.launch {
                        withContext(Dispatchers.IO) { app.database.library().deleteCollection(row.id) }
                        note("Collection removed. Media files were not deleted.")
                        load()
                    }
                })
            }
            if (openId == row.id) members.forEachIndexed { index, item ->
                ListRow(item.name, subtitle = stringResource(R.string.ui_position, index + 1), trailing = {
                    Row {
                        Text("↑", Modifier.clickable {
                            if (index == 0) return@clickable
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    LibraryOrganize.moveUp(app.database.library(), row.id, item.id)
                                }
                                members = withContext(Dispatchers.IO) { app.database.library().membersNow(row.id) }
                            }
                        }.padding(8.dp), color = Hf.colors.primary)
                        Text("✕", Modifier.clickable {
                            scope.launch {
                                withContext(Dispatchers.IO) { app.database.library().removeMember(row.id, item.id) }
                                members = withContext(Dispatchers.IO) { app.database.library().membersNow(row.id) }
                            }
                        }.padding(8.dp), color = Hf.colors.danger)
                    }
                })
            }
        }
    }
}

@Composable
private fun DuplicatePane(note: (String) -> Unit) {
    val app = LocalEnv.current.app
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    var exact by remember { mutableStateOf<List<MediaItem>>(emptyList()) }
    var similar by remember { mutableStateOf<List<SimilarPair>>(emptyList()) }
    var compared by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { exact = withContext(Dispatchers.IO) { app.database.library().duplicates(200) } }
    SecondaryButton(stringResource(R.string.ui_compare_pictures), {
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                val images = app.database.library().queryItems(LibraryQuery.sql(LibraryFilter(kinds = listOf(ContentKind.IMAGE.name), limit = 80)))
                var read = 0
                images.forEach { item ->
                    if (LibraryIndex.dHashOf(item) != null) return@forEach
                    val hash = runCatching { LibraryMetadata.dHash(app, item) }.getOrNull() ?: return@forEach
                    LibraryIndex.storeDHash(app.database.library(), item, hash)
                    read++
                }
                val hashed = images.mapNotNull { item -> app.database.library().item(item.id)?.let { fresh -> LibraryIndex.dHashOf(fresh)?.let { fresh.id to it } } }
                read to LibraryDiscovery.similar(hashed)
            }
            compared = result.first
            similar = result.second
            note("Compared pictures. ${result.first} new hashes stored. ${result.second.size} similar pairs at distance ${LibraryDiscovery.SIMILAR_MAX_DISTANCE} or less. Hashes are not identities.")
        }
    })
    if (exact.isEmpty()) Note(stringResource(R.string.ui_no_exact_hash_duplicates_in_the))
    exact.groupBy { it.contentHash }.forEach { (hash, group) ->
        if (group.size < 2) return@forEach
        ListCard(title = "Exact ${hash.orEmpty().take(8)}") {
            group.forEach { item -> ListRow(item.name, subtitle = "${item.storage} · ${item.availability}", chevron = true, onClick = { nav.push(LibraryRoutes.mediaDetail(item.id)) }) }
        }
    }
    if (similar.isEmpty() && compared == 0) Note(stringResource(R.string.ui_similar_pictures_are_not_guessed))
    similar.forEach { pair ->
        SectionCard("Similar pictures · distance ${pair.distance}") {
            Row {
                listOf(pair.leftId, pair.rightId).forEach { id ->
                    Column(Modifier.weight(1f)) {
                        var item by remember(id) { mutableStateOf<MediaItem?>(null) }
                        LaunchedEffect(id) { item = withContext(Dispatchers.IO) { app.database.library().item(id) } }
                        item?.let { MediaCell(it, null, grid = true, selected = false, selecting = false, onClick = { nav.push(LibraryRoutes.mediaDetail(id)) }) }
                        SecondaryButton(stringResource(R.string.ui_hide_this_copy), { scope.launch {
                            LibraryOrganize.hide(app.database.library(), id, System.currentTimeMillis())
                            similar = similar.filter { it.leftId != id && it.rightId != id }
                            note("Hidden from the library. Original retained; filter by tag hidden to show it.")
                        } })
                    }
                }
            }
            SecondaryButton(stringResource(R.string.ui_keep_both), { similar = similar.filter { it != pair } })
        }
    }
}
