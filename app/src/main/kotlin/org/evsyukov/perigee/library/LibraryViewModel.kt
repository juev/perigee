package org.evsyukov.perigee.library

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.evsyukov.perigee.data.Accounts
import org.evsyukov.perigee.data.Book
import org.evsyukov.perigee.data.BookMetadataOverrides
import org.evsyukov.perigee.data.BookCollection
import org.evsyukov.perigee.data.BookSort
import org.evsyukov.perigee.data.CollectionBook
import org.evsyukov.perigee.data.Covers
import org.evsyukov.perigee.data.Folder
import org.evsyukov.perigee.data.Library
import org.evsyukov.perigee.data.LibraryPreferences
import org.evsyukov.perigee.data.ReadingStatus
import org.evsyukov.perigee.data.Shelf
import org.evsyukov.perigee.server.Server
import org.evsyukov.perigee.server.SyncWork
import org.evsyukov.perigee.sync.BookOrbit
import org.evsyukov.perigee.sync.DeviceChannelException
import org.evsyukov.perigee.sync.IncompatibleServerException
import org.evsyukov.perigee.sync.NotAllowedException
import org.evsyukov.perigee.sync.SignedOutException
import org.evsyukov.perigee.sync.UploadOptions
import org.evsyukov.perigee.sync.UploadPlace
import org.evsyukov.perigee.sync.UploadRefusal
import org.evsyukov.perigee.sync.UploadRefusedException

/** Why a book did not get to the server. */
enum class SendFailure {
    TooLarge,

    /** The server, or the library chosen, does not take files of this format. */
    Format,

    /** The server keeps a file under the name this one would get. */
    NameTaken,

    /** The server does not find the file to be the book its name says. */
    NotABook,
    NoRoom,

    /** The library or folder chosen before is not there any more; the next try asks where to. */
    NoPlace,
    NotAllowed,

    /** Reading is not synced with the server, so it cannot be asked which files it has. */
    NoSync,
    SignedOut,

    /** The file of the book cannot be read here. */
    FileGone,
    Unreachable,
}

/** How far a book is on its way to the server. */
sealed interface Sending {
    /** The book goes once those before it have gone: one file is sent at a time. */
    data object Waiting : Sending

    /** [percent] of the file has gone. */
    data class Running(val percent: Int) : Sending
    data class Failed(val why: SendFailure) : Sending
}

/** A place on the server a book can be sent to, as the reader is offered it. */
data class SendPlace(val place: UploadPlace, val library: String, /** Empty when the library has one folder. */ val folder: String)

/** What the reader is asked before books are sent. */
sealed interface SendQuestion {
    /**
     * The server has books that go by the same titles and authors as [books]:
     * send them all the same? [others], sent with them, are not like any.
     */
    data class Alike(val books: List<Book>, val others: List<Book> = emptyList()) : SendQuestion

    /** Which of the server's libraries and folders to send books to; asked once. */
    data class Where(val books: List<Book>, val places: List<SendPlace>) : SendQuestion

    /**
     * The server takes no file in parts — it keeps its upload session for its own apps — so a book
     * goes there whole, and one cut off on its way is sent again from the beginning. The reader is
     * told that before the file goes.
     */
    data class Whole(val books: List<Book>, val place: UploadPlace) : SendQuestion
}

/** Where the reader is on the way to removing a book from the device. */
sealed interface Removal {
    val book: Book

    /** The server does not have the book: the place, quotes, bookmarks and the rest go with it. */
    data class Lost(override val book: Book) : Removal

    /** The server has the book, and is being told what changed in it here before it goes. */
    data class Syncing(override val book: Book) : Removal

    /** The server has the book and all the reader left in it; it can be downloaded again. */
    data class Kept(override val book: Book) : Removal

    /** The server has the book, but not all that changed in it here, and could not be told now. */
    data class Unsent(override val book: Book) : Removal

    /** The app may only read the folder the book lies in; the reader is to pick the folder again to let it remove files. */
    data class NoWriteAccess(override val book: Book, val folder: Folder) : Removal

    /** The file of the book could not be removed; the book stays. */
    data class Failed(override val book: Book) : Removal
}

data class LibraryState(
    /** False until the stored books have been read; nothing is shown before that. */
    val loaded: Boolean = false,
    val shelf: Shelf = Shelf.All,
    val sort: BookSort = BookSort.Recent,
    /** Books are shown as a grid of covers, not as a list. */
    val grid: Boolean = false,
    val query: String = "",
    /** The author, series or collection that was picked on a grouped shelf. */
    val group: Group? = null,
    val listing: Listing = Listing.Books(emptyList()),
    /** The library has no books at all, whatever the shelf. */
    val empty: Boolean = true,
    val folders: List<Folder> = emptyList(),
    val collections: List<BookCollection> = emptyList(),
    val members: List<CollectionBook> = emptyList(),
    val scanning: Boolean = false,
    /** How many books the look under way has found so far. */
    val found: Int = 0,
    /** Tree URI of the folder downloaded books are put into; null when they stay in the app's storage. */
    val downloadsFolder: String? = null,
    /** Whether the reader is signed in to a server; only then is a book said to be on it or not. */
    val signedIn: Boolean = false,
    /** What the server takes from the reader; null when signed in nowhere, or it could not be asked. */
    val upload: UploadOptions? = null,
    /** Books on their way to the server, and those that did not get there, by their ids. */
    val sending: Map<String, Sending> = emptyMap(),
    val question: SendQuestion? = null,
    val removal: Removal? = null,
) {
    /** Whether the reader can send this book to the server: its file is not there, and the server takes such files from them. */
    fun canSend(book: Book): Boolean =
        book.serverFileId == null && !onTheWay(book) && upload?.librariesFor(book.format)?.isNotEmpty() == true

    /** Whether the book is being sent, waits to be, or was sent in part: the reader can call it off. */
    fun canCancel(book: Book): Boolean = book.serverFileId == null && (onTheWay(book) || book.uploadSession != null)

    private fun onTheWay(book: Book): Boolean = sending[book.id].let { it is Sending.Running || it == Sending.Waiting }
}

/** The library screen: shelves of books, the folders they come from, collections. */
class LibraryViewModel(
    application: Application,
    private val library: Library,
    private val preferences: LibraryPreferences,
    val covers: Covers,
    /** What is done once the reader changed a status or a rating, as telling the server. */
    private val afterChange: suspend () -> Unit = {},
    /** The server books are sent to, and who is signed in to it; without them nothing is offered to be sent. */
    private val orbit: BookOrbit? = null,
    private val accounts: Accounts? = null,
    /** Who looks through the folders; the look goes on when the screen is gone. */
    private val scans: Scans,
    /** Removes a book's document from a folder of the library. */
    private val deleteDocument: DeleteDocument = deleteDocument(application.contentResolver),
    /** The name a book's file had where it came from; null when it is not known. */
    private val nameOf: (Book) -> String? = { originalName(application.contentResolver, it) },
) : AndroidViewModel(application) {

    @Suppress("unused") // The constructor the system makes the model with.
    constructor(application: Application) : this(
        application, Library.get(application), LibraryPreferences.get(application), Covers.get(application),
        { SyncWork.soon(application) },
        Server.get(application), Accounts.get(application),
        ScanWork(application),
    )

    /** [found] is null while no look through the folders is under way. */
    private data class Looking(val query: String = "", val group: Group? = null, val found: Int? = null, val removal: Removal? = null)
    private data class Stored(
        val books: List<Book>, val folders: List<Folder>,
        val collections: List<BookCollection>, val members: List<CollectionBook>,
    )

    /** What is known of the server, and of the books on their way to it. */
    private data class Serving(
        val signedIn: Boolean = false, val upload: UploadOptions? = null,
        val sending: Map<String, Sending> = emptyMap(), val question: SendQuestion? = null,
    )

    private val looking = MutableStateFlow(Looking())
    private val serving = MutableStateFlow(Serving())
    private val requests = Mutex()

    /** One book is sent at a time, in the order they were asked for. */
    private val sendingOne = Mutex()

    /** The books being sent or waiting to be, by their ids; touched on the main thread only. */
    private val sends = HashMap<String, Job>()

    val state: StateFlow<LibraryState> = combine(
        combine(library.books(), library.folders(), library.collections(), library.collectionBooks(), ::Stored),
        preferences.prefs,
        looking,
        serving,
    ) { stored, prefs, looking, serving ->
        // A group belongs to the shelf it was picked on; a collection may have been renamed since.
        val group = looking.group?.takeIf { prefs.shelf.grouped }?.let { picked ->
            if (prefs.shelf != Shelf.Collections) {
                picked
            } else {
                stored.collections.firstOrNull { it.id.toString() == picked.key }?.let { picked.copy(name = it.name) }
            }
        }
        LibraryState(
            loaded = true, shelf = prefs.shelf, sort = prefs.sort, grid = prefs.grid, query = looking.query, group = group,
            listing = withContext(Dispatchers.Default) {
                listing(stored.books, prefs.shelf, prefs.sort, looking.query, group?.key, stored.collections, stored.members)
            },
            empty = stored.books.isEmpty(), folders = stored.folders, collections = stored.collections,
            members = stored.members, scanning = looking.found != null, found = looking.found ?: 0, downloadsFolder = prefs.downloadsFolder,
            signedIn = serving.signedIn, upload = serving.upload, sending = serving.sending, question = serving.question,
            removal = looking.removal,
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, LibraryState())

    init {
        // Folders change behind the app's back; every start looks through them again, unless a look is under way.
        scans.start(again = false)
        viewModelScope.launch {
            scans.found.collect { found ->
                val over = looking.value.found != null && found == null
                looking.update { it.copy(found = found) }
                // A server that could not be asked when the app started may answer now.
                if (over && serving.value.signedIn && serving.value.upload == null) askWhatServerTakes()
            }
        }
        if (accounts != null) {
            viewModelScope.launch {
                // A renewed session is the same reader on the same server; another one is asked anew.
                accounts.account().map { it?.let { account -> account.url to account.user } }.distinctUntilChanged().collect { who ->
                    serving.update { Serving(signedIn = who != null) }
                    if (who != null) {
                        askWhatServerTakes()
                        settleUploads()
                    }
                }
            }
        }
    }

    /** Asks the server what it takes from the reader. Left unknown when it cannot be asked: nothing is offered to be sent then. */
    private suspend fun askWhatServerTakes(): UploadOptions? {
        val options = try {
            orbit?.uploadOptions()
        } catch (e: IOException) {
            null
        }
        serving.update { if (it.signedIn) it.copy(upload = options) else it }
        return options
    }

    /** Files left on their way to the server when the app was last closed: those that got there are marked so. */
    private suspend fun settleUploads() {
        try {
            orbit?.settleUploads()
        } catch (e: IOException) {
            // Asked again in the next round of syncing.
        }
    }

    /** The reader asked for a book to be sent to the server, see [send]. */
    fun send(book: Book) = send(listOf(book))

    /**
     * The reader asked for books to be sent to the server, one after another.
     * Those that look like books the server has are asked about first, all at
     * once; one sent in part goes on from where it was cut off.
     */
    fun send(books: List<Book>) {
        val asked = books.filter { it.serverFileId == null && it.id !in sends }
        if (asked.isEmpty()) return
        val alike = asked.filter { it.serverLikeId != null && it.uploadSession == null }
        if (alike.isNotEmpty()) serving.update { it.copy(question = SendQuestion.Alike(alike, asked - alike.toSet())) } else sendSomewhere(asked)
    }

    /** The reader would send these books, though the server has ones like some of them; none means none. */
    fun sendAnyway(books: List<Book>) = if (books.isEmpty()) dontSend() else sendSomewhere(books)

    /** The reader chose where books are sent; it is remembered, and not asked again. */
    fun sendTo(books: List<Book>, place: UploadPlace) {
        serving.update { it.copy(question = null) }
        viewModelScope.launch {
            accounts?.saveUploadPlace(place.libraryId, place.folderId)
            sendToThePlace(books, place)
        }
    }

    /** The reader would send the books whole, the server taking no file in parts: they go where they were to go. */
    fun sendWholeAnyway() {
        val question = serving.value.question as? SendQuestion.Whole ?: return
        serving.update { it.copy(question = null) }
        for (book in question.books) deliverInTurn(book, question.place)
    }

    /** Whether the server last asked takes a file in parts; when it does not, a book goes there whole. */
    private fun takesFilesWhole(): Boolean = serving.value.upload?.resumable == false

    /**
     * Sends the books to [place], asking the reader first what sending whole costs when the server
     * takes no file in parts: a file cut off then begins again.
     */
    private fun sendToThePlace(books: List<Book>, place: UploadPlace) {
        if (takesFilesWhole()) serving.update { it.copy(question = SendQuestion.Whole(books, place)) }
        else for (book in books) deliverInTurn(book, place)
    }

    /** The reader thought better of sending the books. */
    fun dontSend() = serving.update { it.copy(question = null) }

    /**
     * The reader called off a book on its way to the server, or one sent in
     * part: it stops, and the server lets go of what it got.
     */
    fun cancelSending(book: Book) {
        val send = sends.remove(book.id)
        send?.cancel()
        serving.update { it.copy(sending = it.sending - book.id) }
        viewModelScope.launch {
            send?.join()
            try {
                orbit?.cancelUpload(book.id)
            } catch (e: IOException) {
                // Not signed in any more: the session is the server's to let run out.
            }
        }
    }

    /** Finds where the books go: the place chosen before, the only one there is, or the one the reader is asked for. */
    private fun sendSomewhere(books: List<Book>) {
        serving.update { it.copy(question = null) }
        viewModelScope.launch {
            // Asked anew: libraries come and go on the server.
            val options = try {
                orbit?.uploadOptions()
            } catch (e: SignedOutException) {
                for (book in books) failed(book, SendFailure.SignedOut)
                return@launch
            } catch (e: IOException) {
                null
            }
            if (options == null) {
                for (book in books) failed(book, SendFailure.Unreachable)
                return@launch
            }
            serving.update { it.copy(upload = options) }
            // A library that takes some of the books; the rest are refused by the server, and say so.
            val taking = options.libraries.filter { library -> books.any { library in options.librariesFor(it.format) } }
            val places = taking.flatMap { library ->
                when (library.folders.size) {
                    0 -> listOf(SendPlace(UploadPlace(library.id), library.name, ""))
                    1 -> listOf(SendPlace(UploadPlace(library.id, library.folders[0].id), library.name, ""))
                    else -> library.folders.map { SendPlace(UploadPlace(library.id, it.id), library.name, it.name) }
                }
            }
            val account = accounts?.current()
            val chosen = places.firstOrNull {
                account != null && it.place.libraryId == account.uploadLibraryId && it.place.folderId == account.uploadFolderId
            }
            when {
                places.isEmpty() -> for (book in books) failed(book, if (options.allowed) SendFailure.Format else SendFailure.NotAllowed)
                chosen != null -> sendToThePlace(books, chosen.place)
                places.size == 1 -> sendToThePlace(books, places[0].place)
                else -> serving.update { it.copy(question = SendQuestion.Where(books, places)) }
            }
        }
    }

    /** Sends the book once those asked for before it are sent. */
    private fun deliverInTurn(book: Book, place: UploadPlace) {
        if (book.id in sends) return
        serving.update { it.copy(sending = it.sending + (book.id to Sending.Waiting)) }
        // Known before it runs: it may be called off while it waits.
        val send = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                sendingOne.withLock { deliver(book, place) }
            } finally {
                if (sends[book.id] == coroutineContext.job) sends.remove(book.id)
            }
        }
        sends[book.id] = send
        send.start()
    }

    private suspend fun deliver(book: Book, place: UploadPlace) {
        val orbit = orbit ?: return
        serving.update { it.copy(sending = it.sending + (book.id to Sending.Running(0))) }
        val file = fileOf(book)
        if (file == null) {
            failed(book, SendFailure.FileGone)
            return
        }
        val size = file.length().coerceAtLeast(1)
        try {
            orbit.upload(book, file, place, withContext(Dispatchers.IO) { nameOf(book) }) { sent ->
                val percent = (sent * 100 / size).toInt().coerceIn(0, 100)
                // Told from the thread the file goes from, and far more often than the number changes.
                serving.update { now ->
                    if ((now.sending[book.id] as? Sending.Running)?.percent == percent) now else now.copy(sending = now.sending + (book.id to Sending.Running(percent)))
                }
            }
            // The book itself now says that it is on the server.
            serving.update { it.copy(sending = it.sending - book.id) }
            afterChange()
        } catch (e: UploadRefusedException) {
            // A place that is gone is not gone to again without asking.
            if (e.why == UploadRefusal.NoPlace) accounts?.saveUploadPlace(null, null)
            failed(
                book,
                when (e.why) {
                    UploadRefusal.TooLarge -> SendFailure.TooLarge
                    UploadRefusal.Format -> SendFailure.Format
                    UploadRefusal.NameTaken -> SendFailure.NameTaken
                    UploadRefusal.NotABook -> SendFailure.NotABook
                    UploadRefusal.NoRoom -> SendFailure.NoRoom
                    UploadRefusal.NoPlace -> SendFailure.NoPlace
                },
            )
        } catch (e: NotAllowedException) {
            failed(book, SendFailure.NotAllowed)
        } catch (e: DeviceChannelException) {
            failed(book, SendFailure.NoSync)
        } catch (e: IncompatibleServerException) {
            failed(book, SendFailure.NoSync)
        } catch (e: SignedOutException) {
            failed(book, SendFailure.SignedOut)
        } catch (e: IOException) {
            failed(book, SendFailure.Unreachable)
        }
    }

    private fun failed(book: Book, why: SendFailure) =
        serving.update { it.copy(sending = it.sending + (book.id to Sending.Failed(why))) }

    fun setShelf(shelf: Shelf) {
        looking.update { it.copy(group = null) }
        viewModelScope.launch { preferences.update { it.copy(shelf = shelf) } }
    }

    fun setGrid(grid: Boolean) {
        viewModelScope.launch { preferences.update { it.copy(grid = grid) } }
    }

    fun setSort(sort: BookSort) {
        viewModelScope.launch { preferences.update { it.copy(sort = sort) } }
    }

    fun setQuery(query: String) = looking.update { it.copy(query = query) }

    /** Shows the books of an author, a series or a collection; null returns to the groups. */
    fun openGroup(group: Group?) = looking.update { it.copy(group = group, query = "") }

    internal fun bookDetails(bookId: String) = library.observeBook(bookId)

    internal suspend fun setMetadataOverrides(bookId: String, overrides: BookMetadataOverrides) =
        library.setMetadataOverrides(bookId, overrides)

    fun setFavorite(book: Book, favorite: Boolean) {
        viewModelScope.launch { library.setFavorite(book.id, favorite) }
    }

    /** Choosing the status a book already has takes it off. */
    fun setStatus(book: Book, status: ReadingStatus) {
        viewModelScope.launch {
            library.setStatus(book.id, if (book.status == status) ReadingStatus.None else status)
            afterChange()
        }
    }

    /** One to five stars; choosing the rating a book already has takes it off. */
    fun setRating(book: Book, rating: Int) {
        viewModelScope.launch {
            library.setRating(book.id, if (book.rating == rating) null else rating)
            afterChange()
        }
    }

    /** What the reader writes of a book; an empty one takes the review off. */
    fun setReview(book: Book, review: String) {
        viewModelScope.launch {
            library.setReview(book.id, review)
            afterChange()
        }
    }

    /** Adds a folder the reader picked and looks through it. */
    fun addFolder(uri: String, name: String) = changeFolders { library.addFolder(uri, name) }

    fun removeFolder(folder: Folder) = changeFolders {
        library.removeFolder(folder.id)
        // Downloads go back to the app's own storage rather than to a folder that is no longer looked at.
        preferences.update { if (it.downloadsFolder == folder.uri) it.copy(downloadsFolder = null) else it }
    }

    /** Makes a folder the one downloaded books are put into; it is a folder of the library like the rest. */
    fun setDownloadsFolder(uri: String, name: String) = changeFolders {
        library.addFolder(uri, name)
        preferences.update { it.copy(downloadsFolder = uri, downloadsAsked = true) }
    }

    /** Looks through every folder for new, changed and removed books, from the start. */
    fun rescan() = scans.start(again = true)

    /**
     * Folders change one after another, and a look begins anew after each:
     * the look under way may not know of the change. One that goes on finding
     * books in a folder that was taken away does not put them back, see [Library.found].
     */
    private fun changeFolders(change: suspend () -> Unit) {
        viewModelScope.launch {
            requests.withLock {
                change()
                scans.start(again = true)
            }
        }
    }

    /**
     * The reader asked to remove a book from the device. A book the server has
     * is synced first, so that what the reader left in it is kept there.
     */
    fun askRemove(book: Book) {
        if (book.serverFileId == null) {
            looking.update { it.copy(removal = Removal.Lost(book)) }
            return
        }
        looking.update { it.copy(removal = Removal.Syncing(book)) }
        viewModelScope.launch {
            try {
                orbit?.sync()
            } catch (e: IOException) {
                // What is left unsent is told to the reader.
            }
            val answer = if (library.unsent(book.id)) Removal.Unsent(book) else Removal.Kept(book)
            looking.update { if (it.removal == Removal.Syncing(book)) it.copy(removal = answer) else it }
        }
    }

    fun dontRemove() = looking.update { it.copy(removal = null) }

    /**
     * Removes the book's file, the app's copy of it and its cover, then the
     * book itself with all the reader left in it: a file in a folder is
     * removed too, or the next look would bring the book back.
     */
    fun remove(shown: Book) {
        viewModelScope.launch {
            // Where its files are now: the book may have been opened, or moved, since it was shown.
            val book = library.book(shown.id) ?: shown
            val uri = book.uri
            if (uri != null) {
                val removed = try {
                    deleteDocument(uri)
                } catch (e: SecurityException) {
                    val folder = library.folders().first().firstOrNull { it.id == book.folderId }
                    looking.update { it.copy(removal = if (folder != null) Removal.NoWriteAccess(book, folder) else Removal.Failed(book)) }
                    return@launch
                }
                if (!removed) {
                    looking.update { it.copy(removal = Removal.Failed(book)) }
                    return@launch
                }
            }
            withContext(Dispatchers.IO) {
                if (book.path.isNotEmpty()) File(book.path).delete()
                covers.file(book.id).delete()
            }
            library.remove(book.id)
            serving.update { it.copy(sending = it.sending - book.id) }
            looking.update { it.copy(removal = null) }
        }
    }

    /** Makes a collection, with a book in it if one is given. */
    fun createCollection(name: String, book: Book? = null) {
        viewModelScope.launch {
            val collection = library.collection(name) ?: return@launch
            if (book != null) library.addToCollection(collection.id, book.id)
        }
    }

    fun setInCollection(collection: BookCollection, book: Book, member: Boolean) {
        viewModelScope.launch {
            if (member) library.addToCollection(collection.id, book.id) else library.removeFromCollection(collection.id, book.id)
        }
    }

    fun renameCollection(id: Long, name: String) {
        viewModelScope.launch { library.renameCollection(id, name) }
    }

    fun removeCollection(id: Long) {
        viewModelScope.launch {
            library.removeCollection(id)
            looking.update { if (it.group?.key == id.toString()) it.copy(group = null) else it }
        }
    }

    /** The file to open a book from, see [localCopy]. */
    suspend fun fileOf(book: Book): File? = localCopy(getApplication(), library, book)
}
