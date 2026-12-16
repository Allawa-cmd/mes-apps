package com.focus.guard.screen

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityService.ScreenshotResult
import android.accessibilityservice.AccessibilityService.TakeScreenshotCallback
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorSpace
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.hardware.HardwareBuffer
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Message
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.core.content.ContextCompat
import com.focus.core.Box
import com.focus.core.Detection
import com.focus.core.FaceGender
import com.focus.core.FaceRefiner
import com.focus.core.HitPrints
import com.focus.core.KeywordFilter
import com.focus.core.MovedMemo
import com.focus.core.NsfwRules
import com.focus.core.PixelMemo
import com.focus.core.PixelSource
import com.focus.core.RegionDetector
import com.focus.core.ScreenAnalyzer
import com.focus.core.ScreenNode
import com.focus.core.ScrollTrack
import com.focus.core.SoftBlur
import com.focus.core.SwimwearWords
import com.focus.core.SeenImages
import com.focus.core.UrlText
import com.focus.guard.Protection
import com.focus.guard.admin.Lockdown
import com.focus.guard.admin.SettingsGuard
import com.focus.guard.data.BlockKind
import com.focus.guard.data.Messages
import com.focus.guard.data.Store
import com.focus.guard.filter.BlockLog
import com.focus.guard.filter.Filters
import com.focus.guard.ui.MainActivity
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Callable
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Lecture de l'ecran :
 *  - capture la fenetre de l'appli au premier plan quand l'ecran change (defilement, nouvelle page)
 *    et au moins toutes les 2 s, l'analyse avec l'IA sur le telephone, floute les zones detectees ;
 *  - video detectee (contenu qui change sans defilement) -> ecran noir + retour a l'accueil ;
 *  - 3 images differentes floutees en 1 minute dans la meme appli -> pause + accueil ;
 *  - barre d'adresse de Chrome / Samsung Internet -> page de blocage ;
 *  - recherches porno tapees -> champ efface + page de blocage ;
 *  - navigation privee -> bloquee ; applis de contournement -> bloquees.
 *
 * Batterie : rien ne tourne ecran eteint ; un ecran identique n'est pas reanalyse ; sur un ecran dont une
 * partie seulement a change, l'IA ne recalcule que cette partie (voir PixelMemo) ; une video ou rien n'est
 * trouve est regardee de moins en moins souvent (de 1 a 2 s).
 */
class ScreenGuardService : AccessibilityService() {

    companion object {
        private const val TAG = "FocusScreen"

        @Volatile
        var instance: ScreenGuardService? = null
            private set

        /** Ecart minimal entre deux captures. Le systeme impose le sien (1/3 s, 1 s sur d'anciens Android) : voir slowDownShots. */
        private const val MIN_SHOT_INTERVAL = 360L
        private const val MAX_SHOT_INTERVAL = 1100L

        /** Contenu qui bouge sans defilement (video, animation) : une analyse par seconde, puis moins si rien n'est trouve. */
        private const val CONTENT_SHOT_INTERVAL = 1000L
        private const val CONTENT_SHOT_INTERVAL_MAX = 2000L

        /** Sans aucun evenement (video sans barre de progression...), une capture toutes les 2 s. */
        private const val PERIODIC_MS = 2000L

        /** Une analyse restee sans reponse est abandonnee apres ce delai (sinon plus aucune ne partirait). */
        private const val ANALYSIS_TIMEOUT_MS = 15_000L

        /** Recherche tapee : on attend que la frappe s'arrete ; un mot peut-etre inacheve a droit a un delai de plus. */
        private const val TYPING_PAUSE_MS = 800L
        private const val TYPING_GRACE_MS = 1200L

        /** Dans une page web, un texte plus long qu'une recherche (message, commentaire) n'est pas verifie. */
        private const val MAX_QUERY_CHARS = 100

        /**
         * Quand la page revient a l'ecran (rallumage, volet de notifications referme, retour dans l'appli), ses
         * flous sont remis tout de suite. Pendant ce delai, une analyse qui ne trouve rien ne les retire pas :
         * la premiere capture montre souvent une fenetre pas encore redessinee.
         */
        private const val RETURN_GRACE_MS = 1500L
        private const val SUSPEND_MAX_MS = 2 * 60_000L

        /** Autres applis visibles en meme temps (ecran partage, fenetre flottante, image dans l'image) : une par seconde. */
        private const val SIDE_MS = 1000L

        /** Part de la capture d'une fenetre qui doit etre transparente pour dire qu'on voit la page a travers. */
        private const val SEE_THROUGH_SHARE = 0.15f

        /** Temps laisse au parcours des images d'une fenetre : une appli figee met 5 s a repondre, par element. */
        private const val NODE_WALK_MS = 300L

        /**
         * Video floutee : le flou reste sur toute la video tant qu'elle est a l'ecran. L'IA ne voit pas le maillot sur
         * chaque image (dos tourne, mouvement) : sans ca, le flou s'allumait et s'eteignait sur la meme video. Il faut
         * deux images floutees sur la meme video en STICKY_CONFIRM_MS (une image mal lue seule ne fige rien), et le flou
         * part au changement de video (defilement), ou apres STICKY_CLEAN_RUNS analyses de suite sans rien et
         * STICKY_HOLD_MS sans detection.
         */
        private const val STICKY_CONFIRM_MS = 8000L

        /**
         * Video floutee sur une seule image : le flou reste au moins ce temps-la. Avant, il partait a la premiere
         * analyse sans rien, puis revenait a la suivante : il clignotait sur la meme video.
         */
        private const val MEDIA_HOLD_MS = 3000L
        private const val STICKY_CLEAN_RUNS = 4
        private const val STICKY_HOLD_MS = 4000L

        /** Debut d'une video TikTok (depuis le dernier defilement) : regardee chaque seconde. */
        private const val FRESH_VIDEO_MS = 6000L

        /** Une image capturee si peu de temps apres un defilement montre peut-etre encore la video d'avant. */
        private const val SETTLE_MS = 250L

        /** Zone d'une image de l'ecran a partir de laquelle c'est "la" video ou "la" photo de la page. */
        private const val MEDIA_SHARE = 0.4f

        /**
         * Grille de vignettes (resultats de recherche, profil) : son fond est une grande image de la taille de la page,
         * a ne pas prendre pour une video plein ecran. Pendant un defilement, TikTok ne donne plus ses vignettes pendant
         * un instant : on se souvient donc de la grille quelques secondes.
         */
        private const val GRID_MEMORY_MS = 10_000L

        /**
         * Une capture faite si peu de temps apres un pas de defilement montre une page encore en mouvement (une appli
         * qui defile annonce un pas toutes les 100 a 130 ms).
         */
        private const val SCROLLING_MS = 150L

        /** Sans nouveau pas pendant ce temps, le defilement est fini : la page arretee est analysee aussitot. */
        private const val SCROLL_END_MS = 140L

        /** Page qui glisse doucement sans s'arreter (on lit en faisant defiler) : un regard par seconde. */
        private const val SLOW_SCROLL_EVERY_MS = 1000L

        /** Une page reste "page de maillots" ce temps-la apres le dernier ecran qui le disait (analyses en mouvement). */
        private const val SWIMWEAR_MEMORY_MS = 10_000L


        /**
         * Les images d'une page (demandees a l'appli, qui y repond sur le fil de son affichage : 100 a 300 ms pendant
         * lesquelles elle saccade) sont gardees ce temps-la tant que la page n'a ni defile ni change de fenetre.
         */
        private const val NODE_CACHE_MS = 5000L
        private const val NODE_CACHE_SCENE_MS = 1500L

        /**
         * Voile sombre sur ce qui entre a l'ecran pendant qu'une page qui a des images floutees defile. Essaye sans
         * (19 nov. 2026, S23+) : apres chaque coup de pouce, quatre vignettes en maillot restaient nettes plus d'une
         * seconde, le temps que la page s'arrete et soit analysee.
         */
        private const val CURTAIN_ON = true

        /** Pendant un defilement, un flou que l'analyse ne retrouve pas reste au plus ce temps-la sur son image. */
        private const val CARRY_MS = 2500L

        /** La liste qui defile est redemandee a l'appli apres ce temps sans pas de defilement. */
        private const val SCROLL_AREA_MS = 2000L

        /** Apres une image floutee dans une page qui defile, ce qui entre a l'ecran reste voile jusqu'a son analyse. */
        private const val CURTAIN_MS = 4000L

        /** Diagnostic, allume depuis le PC seulement : adb shell setprop log.tag.FocusDiag DEBUG. */
        private const val DIAG_TAG = "FocusDiag"
        private const val DIAG_MAX_FILES = 900
        private const val DIAG_SESSION_MAX = 1500

        private const val ERR_SECURE = 1
        private const val ERR_INTERVAL = 2
        private const val ERR_OTHER = 3

        // Grilles de points : ecran entier ("a-t-il change ?"), zone analysee, visage.
        private const val SCREEN_SHORT = 18
        private const val SCREEN_LONG = 40
        private const val REGION_GRID = 24
        private const val FACE_GRID = 12

        private val IGNORED = setOf(
            "android", "com.android.systemui", "com.android.settings", "com.samsung.android.honeyboard",
            "com.google.android.inputmethod.latin", "com.android.permissioncontroller",
            "com.google.android.permissioncontroller", "com.samsung.android.app.aodservice",
        )
        /**
         * Paquets du systeme qui n'affichent que des feuilles et des dialogues par-dessus l'appli en cours
         * (partage, "ouvrir avec", demande de permission), meme quand leur fenetre couvre tout l'ecran : la page
         * reste visible autour, ses flous restent.
         */
        private val SHEETS = setOf(
            "android", "com.android.intentresolver", "com.android.permissioncontroller",
            "com.google.android.permissioncontroller",
        )
        val BROWSERS = setOf(
            Lockdown.CHROME, Lockdown.SAMSUNG_INTERNET, "com.chrome.beta", "com.chrome.dev",
            "com.chrome.canary", "com.sec.android.app.sbrowser.beta",
        )
        private val URL_BAR_IDS = mapOf(
            Lockdown.CHROME to listOf("com.android.chrome:id/url_bar", "com.android.chrome:id/search_box_text"),
            Lockdown.SAMSUNG_INTERNET to listOf(
                "com.sec.android.app.sbrowser:id/location_bar_edit_text",
                "com.sec.android.app.sbrowser:id/url_bar_text",
                "com.sec.android.app.sbrowser:id/sbrowser_url_bar",
            ),
        )
        private val SHORT_VIDEO_APPS = setOf(
            "com.zhiliaoapp.musically", "com.ss.android.ugc.trill", "com.ss.android.ugc.aweme",
            "com.zhiliaoapp.musically.go", "com.google.android.youtube", "com.snapchat.android",
        )
        /**
         * TikTok : la page principale est la video plein ecran, d'une video a l'autre en defilant. Une seule seconde
         * au plus entre deux regards, et une detection hors de toute image connue floute toute la fenetre.
         * (Pas YouTube : des heures de longues videos, ou le rythme qui ralentit garde la batterie.)
         */
        private val FULLSCREEN_FEEDS = setOf(
            "com.zhiliaoapp.musically", "com.ss.android.ugc.trill", "com.ss.android.ugc.aweme", "com.zhiliaoapp.musically.go",
        )
        private val MESSAGING = setOf(
            "com.whatsapp", "com.whatsapp.w4b", "com.samsung.android.messaging",
            "com.google.android.apps.messaging", "org.thoughtcrime.securesms", "com.facebook.orca", "com.android.mms",
        )
    }

    /**
     * `overlay` : petite fenetre au premier plan (menu, dialogue) dont Android cache l'appli dessous ;
     * son analyse ne retire jamais les flous poses sur la page (toujours visible dessous).
     */
    private class Target(
        val windowId: Int, val bounds: Rect, val pkg: String, val window: AccessibilityWindowInfo, val overlay: Boolean,
        /** Fenetre secondaire (ecran partage, fenetre flottante) : analysee a son tour, sans bouclier ni ecran noir. */
        val side: Boolean = false,
        /** Zones de cette fenetre cachees par une autre appli posee dessus : rien n'y est floute. */
        val covered: List<Rect> = emptyList(),
    )
    private class Shot(val buffer: HardwareBuffer, val colorSpace: ColorSpace?, val origin: Rect)
    private class NodeBox(val rect: Rect, val video: Boolean, val cls: String = "", val id: String = "")
    private class UrlBar(val text: String, val focused: Boolean)
    private class Abandoned : RuntimeException()

    /**
     * Ce que l'appli decrit de sa page : ses images, si le parcours est alle au bout (`cut` : arrete par son delai, ou
     * pas fait), et si un texte de la page parle de maillots de bain (recherche, mot-diese : voir SwimwearWords).
     */
    private class Walk(val nodes: List<NodeBox>, val cut: Boolean, val swimwear: Boolean, val ms: Long)

    /** Flous d'une page au moment ou elle a quitte l'ecran, a remettre tels quels a son retour. */
    private class Suspended(val pkg: String?, val windowId: Int, val items: List<BlurItem>, val at: Long)

    /** Ce a quoi se rapportent les coordonnees gardees en memoire d'une analyse a l'autre. */
    private data class MemoScope(val windowId: Int, val width: Int, val height: Int)

    private class Analysis(
        val target: Target,
        val items: List<BlurItem>,
        val reason: String?,
        val videoHit: Boolean,
        /** Nudite grave et sure : seule elle declenche l'ecran noir dans une video. */
        val severe: Boolean,
        val frame: Bitmap?,
        val signature: IntArray?,
        val unchanged: Boolean,
        val scrolled: Boolean,
        val regionSig: IntArray?,
        val firstRect: Rect?,
        /** Moment de la capture (uptimeMillis). */
        val capturedAt: Long,
        /** L'ecran n'a presque plus rien de commun avec la derniere analyse (nouvelle page, nouvelle video). */
        val sceneChange: Boolean,
        /** Largeur de la capture, pour comparer les empreintes des images. */
        val printWidth: Int,
        /** Fenetre en partie transparente : on voit a travers elle la page d'en dessous. */
        val seeThrough: Boolean,
        /** L'appli decrivait ses vignettes au moment de la capture (elle ne le fait plus pendant un defilement rapide). */
        val grid: Boolean = false,
        /** Le parcours des images de l'appli est alle au bout (faux : appli trop lente a repondre, images manquantes). */
        val nodesOk: Boolean = true,
        /**
         * Video ou photo plein ecran (TikTok, Reels, Shorts, photo ouverte) : sa zone a l'ecran et sa version floutee.
         * Une detection dedans floute toute la video, pas seulement la zone detectee (le corps bouge, un petit flou
         * laisse voir le reste).
         */
        val media: Rect? = null,
        val mediaBlur: Bitmap? = null,
    )

    /** Petite grille de points d'une zone de la capture. Reutilisee a chaque fois : fil d'analyse seulement. */
    private class Grid(private val cols: Int, private val rows: Int) {
        private val bitmap = Bitmap.createBitmap(cols, rows, Bitmap.Config.ARGB_8888)
        private val canvas = Canvas(bitmap)
        private val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC) }
        private val target = Rect(0, 0, cols, rows)
        private val px = IntArray(cols * rows)

        private fun sample(src: Bitmap, r: Rect) {
            canvas.drawBitmap(src, r, target, paint)
            bitmap.getPixels(px, 0, cols, 0, 0, cols, rows)
        }

        /** Part de points transparents dans la zone lue en dernier. */
        fun translucentShare(): Float = px.count { (it ushr 24) < 0xF0 }.toFloat() / px.size

        /** Luminosite de chaque point (0 a 255). */
        fun luma(src: Bitmap, r: Rect): IntArray {
            sample(src, r)
            return IntArray(px.size) {
                val p = px[it]
                (((p shr 16) and 0xFF) * 3 + ((p shr 8) and 0xFF) * 6 + (p and 0xFF)) / 10
            }
        }

        /** Rouge, vert et bleu de chaque point. */
        fun rgb(src: Bitmap, r: Rect): IntArray {
            sample(src, r)
            val out = IntArray(px.size * 3)
            for (i in px.indices) {
                val p = px[i]
                out[3 * i] = (p shr 16) and 0xFF
                out[3 * i + 1] = (p shr 8) and 0xFF
                out[3 * i + 2] = p and 0xFF
            }
            return out
        }
    }

    /** Aucune tache confiee a ce fil ne peut tuer le processus : l'erreur est notee, et le fil continue. */
    private class SafeHandler(looper: Looper, private val onError: (Throwable) -> Unit) : Handler(looper) {
        override fun dispatchMessage(msg: Message) {
            try {
                super.dispatchMessage(msg)
            } catch (t: Throwable) {
                onError(t)
            }
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private var worker: HandlerThread? = null
    private var work: Handler? = null

    @Volatile
    private var detector: NsfwDetector? = null

    @Volatile
    private var faceModel: FaceGenderClassifier? = null
    private lateinit var overlays: OverlayManager
    /** Verrou moyen : pages qui coupent Focus refermees, heure et DNS prive remis (fil focus-a11y). */
    private var tamper: TamperGuard? = null
    /** Fil du verrou : jamais retarde par l'analyse des images (qui occupe focus-a11y). Endormi hors des reglages. */
    private var lockThread: HandlerThread? = null
    private var settingsGuard: SettingsGuard? = null
    private lateinit var power: PowerManager
    private val filterPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    // --- Fil d'analyse "focus-vision" uniquement ---
    private val screenGridTall = Grid(SCREEN_SHORT, SCREEN_LONG)
    private val screenGridWide = Grid(SCREEN_LONG, SCREEN_SHORT)
    private val regionGrid = Grid(REGION_GRID, REGION_GRID)
    private val faceGrid = Grid(FACE_GRID, FACE_GRID)
    private val spotGrid = Grid(8, 8)

    /** Zones deja analysees et visages deja classes, repris tels quels tant que leurs pixels n'ont pas change. */
    private val regionMemo = PixelMemo<List<Detection>>(capacity = 64)
    private val faceMemo = PixelMemo<Float?>(capacity = 48)
    /** Vignettes deja analysees, reconnues ou qu'elles soient apres un defilement (voir MovedMemo). */
    private val movedMemo = MovedMemo(capacity = 32)
    private var memoScope: MemoScope? = null

    /**
     * Fil "focus-a11y" : toute la logique (appels au systeme, choix de la fenetre, captures,
     * barre d'adresse, recherches). Le fil principal ne fait que recevoir les evenements et
     * afficher les calques : l'interface de Focus ne peut plus etre bloquee.
     */
    private var ctlThread: HandlerThread? = null
    private lateinit var ctl: Handler
    private val ctlExecutor = Executor { r -> ctl.post(r) }
    private val contentPending = AtomicBoolean(false)
    @Volatile private var lastContentPkg: String? = null

    /** Ecran allume (suivi par les annonces du systeme, verifie toutes les 30 s). Ecran eteint, rien ne tourne. */
    @Volatile private var screenOn = true
    private var lastScreenProbeAt = 0L

    /**
     * Economie d'energie d'Android allumee, ou telephone qui chauffe (le systeme commence a le ralentir) : l'IA reste
     * sur 2 coeurs meme pour une page nouvelle, au lieu de 4. Memes resultats, quelques centiemes de seconde de plus
     * par passage, et moins de chaleur et de batterie au moment ou le telephone en manque. Tenu a jour par le systeme.
     */
    @Volatile private var economy = false
    private var thermalListener: PowerManager.OnThermalStatusChangedListener? = null

    val modelReady: Boolean get() = detector != null

    // Etat de l'analyse (fil focus-a11y ; lu par le fil d'analyse entre deux passes).
    private var analysisScheduled = false
    private var analysisDueAt = 0L
    private var analysisRunning = false
    private var analysisStartedAt = 0L
    /** Numero de l'analyse en cours : une reponse qui porte un autre numero arrive trop tard et est ignoree. */
    @Volatile private var analysisEpoch = 0
    /** Le fil d'analyse est en plein calcul (une analyse longue n'est pas une analyse perdue). */
    @Volatile private var workerBusy = false
    /** Captures refusees de suite par Android pour une raison inattendue (ecran Diagnostic). */
    private var captureFailures = 0
    private var lastPrimaryShotAt = 0L
    private var rerunRequested = false
    /** La reanalyse demandee vient d'un defilement / changement d'ecran (rapide) et pas d'une animation. */
    private var rerunFast = false
    private var lastShotAt = 0L
    private var minShotInterval = MIN_SHOT_INTERVAL
    private var shotsSinceSlowDown = 0
    @Volatile private var lastScrollAt = 0L
    private var scrolledSinceLastAnalysis = false
    private var scrolledSinceLastPositive = false
    /** Analyses de suite sans rien trouver sur un contenu qui bouge : au-dela de quelques-unes, on espace. */
    private var cleanStreak = 0
    private var staleStreak = 0
    private var periodicPosted = false
    /** Android 11-13 : capture d'ou viennent les flous affiches, et dernier mouvement de la page. */
    private var blursCapturedAt = 0L
    private var lastLayoutChangeAt = 0L
    private var screenReceiver: BroadcastReceiver? = null
    private val keyguard by lazy { getSystemService(android.app.KeyguardManager::class.java) }

    @Volatile private var lastAnalysisWindowId = -1
    @Volatile private var lastSignature: IntArray? = null

    private var lastPositiveAt = 0L
    private var lastPositiveWindowId = -1
    private var lastPositiveRect: Rect? = null
    private var lastPositiveSig: IntArray? = null
    private val positiveLog = ArrayDeque<Pair<String, Long>>()
    /** Images deja comptees depuis 1 minute, reconnues meme apres avoir defile. */
    private val seen = SeenImages()
    private var currentPackage: String? = null
    private var lastUrlCheckAt = 0L
    private var pendingTextCheck: Runnable? = null
    /** Recherche en cours de saisie dans la barre d'adresse : son texte, et depuis quand il n'a pas bouge. */
    private var typingText: String? = null
    private var typingSince = 0L
    private var urlRecheck: Runnable? = null
    /** Navigateurs dont la barre d'adresse a ete trouvee par son identifiant (le repli devient inutile). */
    private val urlIdsSeen = HashSet<String>()

    /** Flous affiches en ce moment et leur fenetre (fil focus-a11y) ; gardes quand la page quitte l'ecran. */
    private var shown: List<BlurItem> = emptyList()
    private var shownPkg: String? = null
    private var shownWindowId = -1
    private var suspended: Suspended? = null
    private var keepBlursUntil = 0L
    /** Flous poses dans un menu ou une feuille ouverte par-dessus la page (ils font partie de `shown`). */
    private var menuShown: List<BlurItem> = emptyList()

    // --- Plusieurs applis a l'ecran : ecran partage, fenetre flottante, image dans l'image (fil focus-a11y) ---
    /** Flous des fenetres secondaires, fenetre par fenetre. Ceux de la fenetre principale sont dans `shown`. */
    private val sideBlurs = LinkedHashMap<Int, List<BlurItem>>()
    /** Derniere image analysee de chaque fenetre secondaire (lue aussi par le fil d'analyse). */
    private val sideSignatures = ConcurrentHashMap<Int, IntArray>()
    private var hasSides = false
    private var sideWanted = false
    private var sideTurn = 0
    private var sidePosted = false

    // --- Video floutee en entier et gardee floutee (fil focus-a11y), voir STICKY_CONFIRM_MS ---
    /** Flou de toute la video, garde tant qu'elle est a l'ecran. */
    private var sticky: BlurItem? = null
    private var stickyWindowId = -1
    private var stickyLastHitAt = 0L
    private var stickyClean = 0
    /** Images floutees sur la video en cours (zone de la video, moment), pas encore gardees. */
    private var mediaHitRect: Rect? = null
    private var mediaHitAt = 0L
    /** Captures de transition ignorees de suite juste apres un defilement (3 au plus, puis on les croit). */
    private var settleRetries = 0

    /** Pas de defilement annonces par l'appli au premier plan : les flous suivent leur image (voir ScrollTrack). */
    private val track = ScrollTrack()
    /** Le rideau est arme jusqu'a ce moment (page avec des images floutees) : voir OverlayManager.armCurtain. */
    private var curtainUntil = 0L
    /**
     * Defilement rapide sous le rideau : aucune analyse ne part avant ce moment (ni sur un pas de defilement, ni sur
     * un "contenu change" de l'appli, qui en envoie sans arret pendant qu'elle defile). Voir onScrolled.
     */
    private var holdAnalysisUntil = 0L
    /** Pas de defilement en dessous duquel la page est presque arretee (fin d'un elan) : environ 40 px sur un S23+. */
    private val slowStepPx by lazy { (14 * resources.displayMetrics.density).toInt() }
    /** Liste qui defile en ce moment (sa zone a l'ecran), pour ne pas la redemander a chaque pas. */
    private var scrollAreaKey: String? = null
    private var scrollArea: Box? = null
    private var scrollAreaAt = 0L

    /**
     * Numero de la page a l'ecran : il change quand l'appli au premier plan change ou que l'ecran se couvre. Une
     * analyse commencee avant ne vaut plus rien : sans ca, quitter TikTok pendant une analyse posait son flou sur
     * l'ecran d'accueil, ou il restait.
     */
    private var pageEpoch = 0
    private var analysisPageEpoch = 0

    /** Fil d'analyse : derniere grille de vignettes vue (fenetre, zone, moment), et si la capture en cours en montre une. */
    private var gridSeen = false
    /** Fil d'analyse : images de la page gardees d'une analyse a l'autre (voir NODE_CACHE_MS). */
    private var nodeCache: Walk? = null
    /** Fil d'analyse : derniere fois qu'une page de cette fenetre parlait de maillots. */
    private var swimwearWindowId = -1
    private var swimwearAt = 0L
    /**
     * Fil qui demande ses images a l'appli. Elle met 100 a 300 ms a repondre : pendant ce temps, le fil d'analyse fait
     * deja passer dans l'IA les carres qui couvrent la fenetre, au lieu d'attendre.
     */
    private val walker = Executors.newSingleThreadExecutor { r -> Thread(r, "focus-nodes") }
    private var nodeCacheWindowId = -1
    private var nodeCacheStamp = -1
    private var nodeCacheAt = 0L
    /** Fil d'analyse : vignettes de la derniere grille vue, pour donner leur forme aux flous poses en plein defilement. */
    private var gridCells: List<Box> = emptyList()
    /** Change a chaque defilement et a chaque changement de fenetre : les images gardees ne valent plus. */
    @Volatile private var layoutStamp = 0
    /** Longueur du dernier pas de defilement, en pixels (lue aussi par le fil d'analyse). */
    @Volatile private var lastStepPx = 0
    /** Dernier pas rapide : une page qui glisse doucement depuis plus d'une seconde n'est pas une fin d'elan. */
    private var lastFastStepAt = 0L
    /** Analyses de suite qui n'ont pas vu la page comme il faut (3 au plus, puis on les croit). */
    private var incompleteStreak = 0
    private var gridWindowId = -1
    private var gridBox: Box? = null
    private var gridAt = 0L

    /** Fil d'ecriture des captures du diagnostic (cree a la premiere capture gardee). */
    private var diagThread: HandlerThread? = null
    private var diagHandler: Handler? = null
    private var diagCount = 0

    // --- Cycle de vie ---

    override fun onServiceConnected() {
        super.onServiceConnected()
        if (!Store.protectionEnabled) {
            disableSelf()
            return
        }
        power = getSystemService(PowerManager::class.java)
        overlays = OverlayManager(this, track)
        screenOn = power.isInteractive
        val c = HandlerThread("focus-a11y").apply { start() }
        ctlThread = c
        ctl = SafeHandler(c.looper) { t ->
            // Une erreur imprevue ne doit ni fermer Focus ni laisser l'analyse "en cours" pour toujours.
            analysisRunning = false
            Log.e(TAG, "erreur sur le fil focus-a11y", t)
        }
        val t = HandlerThread("focus-vision").apply { start() }
        worker = t
        work = SafeHandler(t.looper) { e ->
            workerBusy = false
            Log.e(TAG, "erreur sur le fil d'analyse", e)
        }.also { it.post { loadDetector() } }
        instance = this
        updateEconomy()
        try {
            val l = PowerManager.OnThermalStatusChangedListener { updateEconomy() }
            power.addThermalStatusListener(ctlExecutor, l)
            thermalListener = l
        } catch (e: Throwable) {
            Log.w(TAG, "suivi de la chaleur indisponible", e)
        }
        val lt = HandlerThread("focus-lock").apply { start() }
        lockThread = lt
        val lock = SafeHandler(lt.looper) { e -> Log.e(TAG, "erreur sur le fil du verrou", e) }
        tamper = TamperGuard(this, lock) { ctl.post { safely { showLocked() } } }
        settingsGuard = SettingsGuard(this, ctl).also { g -> ctl.post { safely { g.start() } } }
        ctl.post { if (screenOn) schedulePeriodic(PERIODIC_MS) }
        ctl.postDelayed(watchdog, 5_000)
        ctl.post { safely { Protection.ensureVpn(this) } }
        val r = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.action) {
                    Intent.ACTION_SCREEN_OFF -> {
                        // Tout de suite : ni flou ni page de blocage ne doivent rester sur l'ecran de verrouillage
                        // (la page de blocage couvrirait aussi un appel entrant).
                        screenOn = false
                        safely {
                            overlays.clearBlurs()
                            overlays.hideShield()
                            overlays.hideBlock()
                        }
                        ctl.post { safely { onScreenState(false) } }
                    }
                    Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> ctl.post { safely { onScreenState(true) } }
                    PowerManager.ACTION_POWER_SAVE_MODE_CHANGED -> updateEconomy()
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
        }
        // Annonces envoyees par le systeme seulement : aucune autre appli n'a a nous les envoyer.
        ContextCompat.registerReceiver(this, r, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        screenReceiver = r
        // Diagnostic eteint : les captures d'une session de diagnostic precedente sont effacees (elles montrent tout ce
        // qui etait a l'ecran). Il s'eteint tout seul au redemarrage du telephone.
        if (!diagOn()) work?.post { wipeDiag() }
        Log.i(TAG, "Lecture d'ecran active")
    }

    /** Ecran allume / eteint (fil focus-a11y). Eteint : plus aucune capture, plus aucun minuteur. */
    private fun onScreenState(on: Boolean) {
        screenOn = on
        if (on) {
            schedulePeriodic(PERIODIC_MS)
            // Au plus vite : si c'est la meme page qu'avant l'extinction, ses flous reviennent aussitot (resumeBlurs).
            requestAnalysis(0)
        } else {
            ctl.removeCallbacks(periodic)
            periodicPosted = false
            ctl.removeCallbacks(analyzeNow)
            analysisScheduled = false
            pendingTextCheck?.let { ctl.removeCallbacks(it) }
            pendingTextCheck = null
            // (Sinon une page de blocage pourrait se poser sur l'ecran de verrouillage 2 s apres l'extinction.)
            urlRecheck?.let { ctl.removeCallbacks(it) }
            urlRecheck = null
            ctl.removeCallbacks(sideTick)
            sidePosted = false
            clearScreenOverlays("ecran eteint")
        }
    }

    /**
     * La page dont on avait garde les flous est revenue a l'ecran (ecran rallume, volet de notifications referme,
     * retour dans l'appli) : on les remet tout de suite, sans attendre la fin d'une analyse. Sans ca, l'image reste
     * nette une demi-seconde a chaque retour, et tant qu'un menu reste ouvert par-dessus la page au rallumage
     * (la page sous un menu n'est plus analysee).
     */
    private fun resumeBlurs(t: Target) {
        val s = suspended ?: return
        if (SystemClock.elapsedRealtime() - s.at > SUSPEND_MAX_MS) {
            suspended = null
            return
        }
        // Une autre appli est devant : on garde les flous pour le retour de la bonne.
        if (t.pkg != s.pkg) return
        suspended = null
        // Meme appli mais autre fenetre (autre page) : ces flous ne valent plus. Un menu, lui, est pose sur la page.
        if (!t.overlay && t.windowId != s.windowId) return
        if (overlays.hasBlurs()) return
        Log.i(TAG, "Flous remis au retour de la page : ${s.items.size}")
        val now = SystemClock.uptimeMillis()
        // (Ils repartent de maintenant : les defilements faits ailleurs entre-temps ne les concernent pas.)
        showBlurs(s.items.map { if (it.follows) BlurItem(it.rect, it.bitmap, it.prints, now, follows = true) else it }, s.pkg, s.windowId)
        blursCapturedAt = now
        keepBlursUntil = now + RETURN_GRACE_MS
    }

    private fun showBlurs(items: List<BlurItem>, pkg: String?, windowId: Int) {
        shown = items
        menuShown = emptyList()
        shownPkg = pkg
        shownWindowId = windowId
        if (suspended?.windowId == windowId) suspended = null
        refreshBlurs()
    }

    /** Affiche les flous de la fenetre principale et ceux des fenetres secondaires. */
    private fun refreshBlurs() {
        val all = if (sideBlurs.isEmpty()) shown else shown + sideBlurs.values.flatten()
        overlays.setBlurs(all)
    }

    /** Android 11-13 : flous ajoutes a ceux d'une page qui n'a pas bouge. */
    private fun addBlurs(items: List<BlurItem>) {
        val fresh = items.filter { n -> shown.none { it.rect.contains(n.rect) } }
        if (fresh.isEmpty()) return
        shown = shown + fresh
        refreshBlurs()
    }

    /**
     * Flous d'un menu ou d'une feuille ouverte par-dessus la page : ils remplacent ceux du passage precedent dans
     * ce menu (sinon ils s'empileraient tant qu'il reste ouvert) ; ceux de la page restent.
     */
    private fun setMenuBlurs(items: List<BlurItem>) {
        if (items.isEmpty() && menuShown.isEmpty()) return
        val old = menuShown.toSet()
        shown = shown.filter { it !in old } + items
        menuShown = items
        refreshBlurs()
    }

    /** Flous de la page seule, sans ceux d'un menu ouvert par-dessus. */
    private fun pageBlurs(): List<BlurItem> = if (menuShown.isEmpty()) shown else shown - menuShown.toSet()

    private fun dropBlurs() {
        releaseSticky()
        shown = emptyList()
        menuShown = emptyList()
        refreshBlurs()
    }

    /** La video floutee n'est plus celle a l'ecran (defilement, autre page) : son flou n'est plus garde. */
    private fun releaseSticky() {
        sticky = null
        stickyWindowId = -1
        stickyClean = 0
        mediaHitRect = null
    }

    /** Plus rien a proteger a l'ecran (verrouille, eteint, volet de notifications, pas d'appli) : on retire les calques. */
    private fun clearScreenOverlays(reason: String) {
        // Une analyse en cours a ete faite sur la page d'avant : son resultat ne sera pas affiche.
        pageEpoch++
        layoutStamp++
        // La page n'a pas change, elle est seulement cachee : ses flous sont gardes pour son retour, a la place ou
        // le defilement les a menes.
        val page = pageBlurs().mapNotNull { settled(it) }
        if (page.isNotEmpty()) {
            Log.d(TAG, "Flous retires (${page.size}) : $reason")
            suspended = Suspended(shownPkg, shownWindowId, page, SystemClock.elapsedRealtime())
        }
        track.clear()
        scrollAreaKey = null
        curtainUntil = 0L
        holdAnalysisUntil = 0L
        incompleteStreak = 0
        ctl.removeCallbacks(scrollEnd)
        sideBlurs.clear()
        sideSignatures.clear()
        dropBlurs()
        overlays.clearBlurs()
        overlays.hideShield()
        // L'image gardee pour le bouclier montrerait l'ancienne appli par-dessus la nouvelle.
        overlays.forgetFrame()
        // Sinon, de retour sur la meme page (volet ferme, ecran deverrouille), l'analyse se croirait
        // inutile ("rien n'a change") et les images resteraient nettes.
        lastSignature = null
        lastPositiveRect = null
    }

    /** Place d'un flou a cet instant : celle de sa capture, deplacee d'autant que la page a defile depuis. */
    private fun placeNow(item: BlurItem): Rect {
        if (!item.follows) return item.rect
        val r = item.rect
        val s = track.moved(Box(r.left, r.top, r.right, r.bottom), item.at)
        if (s.isZero) return r
        val out = Rect(r)
        out.offset(s.dx, s.dy)
        // Ce qui est sorti de la liste qui defile n'est plus a l'ecran.
        s.area?.let { if (!out.intersect(it.left, it.top, it.right, it.bottom)) out.setEmpty() }
        return out
    }

    /** Le meme flou, pose la ou le defilement l'a mene, et qui ne suit plus rien (fenetre passee sur le cote). */
    private fun pinned(item: BlurItem): BlurItem? =
        settled(item)?.let { if (it.follows) BlurItem(it.rect, it.bitmap, it.prints, it.at, follows = false) else it }

    /** Le meme flou, fige la ou le defilement l'a mene (null s'il est sorti de l'ecran). */
    private fun settled(item: BlurItem): BlurItem? {
        if (!item.follows) return item
        val r = placeNow(item)
        if (r.width() < 8 || r.height() < 8) return null
        return if (r == item.rect) item else BlurItem(r, item.bitmap, item.prints, SystemClock.uptimeMillis(), follows = true)
    }

    /** Charge ce qui manque (appele au demarrage, puis par la surveillance tant qu'un modele n'est pas la). */
    private fun loadDetector() {
        if (detector == null) {
            try {
                detector = NsfwDetector(this)
                Store.modelError = null
            } catch (t: Throwable) {
                Store.modelError = t.message ?: t.javaClass.simpleName
                Log.e(TAG, "Modele IA", t)
            }
        }
        // Modele homme / femme : sans lui, les regles se fient au genre donne par NudeNet, qui prend les hommes aux
        // cheveux longs pour des femmes.
        if (faceModel == null) {
            faceModel = try {
                FaceGenderClassifier(this)
            } catch (t: Throwable) {
                Log.e(TAG, "Modele homme/femme", t)
                null
            }
        }
        Store.faceModelReady = faceModel != null
        // L'IA est prete : premiere analyse sans attendre le prochain passage.
        if (::ctl.isInitialized) ctl.post { safely { requestAnalysis(0) } }
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        cleanup()
        super.onDestroy()
    }

    /** Economie d'energie / chaleur (voir `economy`) : relu a chaque annonce du systeme. */
    private fun updateEconomy() {
        val was = economy
        economy = try {
            power.isPowerSaveMode || power.currentThermalStatus >= PowerManager.THERMAL_STATUS_MODERATE
        } catch (_: Throwable) {
            false
        }
        if (economy != was) Log.i(TAG, if (economy) "Economie d'energie ou chaleur : IA sur 2 coeurs" else "IA de nouveau sur 4 coeurs pour les pages nouvelles")
    }

    private fun cleanup() {
        if (instance === this) instance = null
        thermalListener?.let { l ->
            try {
                power.removeThermalStatusListener(l)
            } catch (_: Throwable) {
            }
        }
        thermalListener = null
        settingsGuard?.stop()
        settingsGuard = null
        tamper = null
        lockThread?.quitSafely()
        lockThread = null
        main.removeCallbacksAndMessages(null)
        if (::ctl.isInitialized) ctl.removeCallbacksAndMessages(null)
        ctlThread?.quitSafely()
        ctlThread = null
        screenReceiver?.let {
            try {
                unregisterReceiver(it)
            } catch (_: Throwable) {
            }
        }
        screenReceiver = null
        if (::overlays.isInitialized) overlays.clearAll()
        val w = work
        w?.post {
            detector?.close()
            detector = null
            faceModel?.close()
            faceModel = null
        }
        worker?.quitSafely()
        worker = null
        work = null
        diagThread?.quitSafely()
        diagThread = null
        diagHandler = null
        try {
            walker.shutdownNow()
        } catch (_: Throwable) {
        }
    }

    /** Appele quand la protection est desactivee (apres 24 h ou sortie de secours). */
    fun shutdown() {
        main.post {
            cleanup()
            try {
                disableSelf()
            } catch (_: Throwable) {
            }
        }
    }

    /**
     * Garantit une capture au moins toutes les 2 s tant que l'ecran est allume (les videos ne previennent pas
     * quand leur image change). N'ajoute rien quand les evenements de l'appli ont deja declenche une capture.
     */
    private val periodic = object : Runnable {
        override fun run() {
            periodicPosted = false
            if (!screenOn) return
            var next = periodicInterval(SystemClock.uptimeMillis())
            if (Store.protectionEnabled) {
                safely {
                    val now = SystemClock.uptimeMillis()
                    // (Tant que le fil d'analyse calcule vraiment, on lui laisse quatre fois plus de temps : sur
                    // un appareil lent, abandonner a 15 s jetterait chaque resultat et plus rien ne serait floute.)
                    val waited = now - analysisStartedAt
                    if (analysisRunning && waited > ANALYSIS_TIMEOUT_MS && (!workerBusy || waited > 4 * ANALYSIS_TIMEOUT_MS)) {
                        // Capture ou analyse restee sans reponse : on repart, sa reponse eventuelle sera ignoree.
                        Log.w(TAG, "Analyse sans reponse : relance")
                        analysisEpoch++
                        analysisRunning = false
                    }
                    val since = now - lastPrimaryShotAt
                    val every = periodicInterval(now)
                    if (since >= every - 50) requestAnalysis(0) else next = every - since
                }
            }
            schedulePeriodic(next)
        }
    }

    /**
     * Ecart entre deux captures sans aucun evenement : 2 s, et 1 s dans les premieres secondes d'une video TikTok
     * (le maillot apparait souvent tout de suite, et la lecture d'une video ne previent de rien).
     */
    private fun periodicInterval(now: Long): Long =
        if (currentPackage in FULLSCREEN_FEEDS && now - lastScrollAt < FRESH_VIDEO_MS) CONTENT_SHOT_INTERVAL else PERIODIC_MS

    private fun schedulePeriodic(delayMs: Long) {
        if (periodicPosted) return
        periodicPosted = true
        ctl.postDelayed(periodic, delayMs.coerceAtLeast(250))
    }

    private val watchdog = object : Runnable {
        override fun run() {
            if (!Store.protectionEnabled) {
                shutdown()
                return
            }
            safely {
                Protection.ensureVpn(this@ScreenGuardService)
                // Un modele qui n'a pas pu se charger (memoire juste au redemarrage) : nouvel essai.
                if (detector == null || faceModel == null) work?.post { loadDetector() }
                // Filet de securite si une annonce "ecran allume / eteint" s'est perdue.
                val on = power.isInteractive
                if (on != screenOn || (on && !periodicPosted)) onScreenState(on)
            }
            ctl.postDelayed(this, 30_000)
        }
    }

    private inline fun safely(block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            Log.w(TAG, "erreur", t)
        }
    }

    /**
     * Diagnostic allume depuis le PC (adb shell setprop log.tag.FocusDiag DEBUG) : chaque analyse est detaillee dans
     * le journal et sa capture gardee dans Android/data/com.focus.guard/files/diag, pour la rejouer sur le PC.
     * Eteint par defaut, et rien ne permet de l'allumer depuis le telephone.
     */
    private fun diagOn(): Boolean = try {
        Log.isLoggable(DIAG_TAG, Log.DEBUG)
    } catch (_: Throwable) {
        false
    }

    // --- Evenements (recus sur le fil principal, traites sur focus-a11y) ---

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val e = event ?: return
        if (!Store.protectionEnabled || instance == null) return
        if (!screenOn) {
            // Ecran eteint : rien a faire. (Si l'annonce "ecran allume" tarde, on verifie, au plus une fois par seconde.)
            val now = SystemClock.uptimeMillis()
            if (now - lastScreenProbeAt < 1000) return
            lastScreenProbeAt = now
            if (!power.isInteractive) return
            ctl.post { safely { onScreenState(true) } }
        }
        // Les changements de fenetres (volet, ecran de verrouillage, multi-fenetre) n'ont pas toujours de paquet.
        if (e.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
            ctl.post { safely { onWindowsChanged() } }
            return
        }
        val pkg = e.packageName?.toString() ?: return
        if (pkg == packageName) return
        try {
            val type = e.eventType
            if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
                tamper?.onEvent(pkg, e.windowId, type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
            }
            when (type) {
                AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> ctl.post { safely { onWindowStateChanged(pkg) } }
                AccessibilityEvent.TYPE_VIEW_SCROLLED -> {
                    val cls = e.className?.toString().orEmpty()
                    val dx = e.scrollDeltaX
                    val dy = e.scrollDeltaY
                    val windowId = e.windowId
                    // Heure du pas : celle ou l'appli l'a annonce (sinon celle ou il nous arrive).
                    val now = SystemClock.uptimeMillis()
                    val at = e.eventTime.takeIf { it in (now - 500)..now } ?: now
                    // (La liste qui defile est demandee a l'appli depuis le fil focus-a11y, sur une copie de l'evenement.)
                    val moved = (dx != 0 || dy != 0) && !(dx == -1 && dy == -1)
                    val copy = if (moved && Build.VERSION.SDK_INT >= 34) AccessibilityEvent(e) else null
                    ctl.post { safely { onScrolled(pkg, cls, windowId, dx, dy, at, copy) } }
                }
                AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
                    // Tres frequent : un seul traitement en attente a la fois.
                    lastContentPkg = pkg
                    if (contentPending.compareAndSet(false, true)) {
                        ctl.post {
                            contentPending.set(false)
                            safely {
                                // Animation / video : au plus une analyse par seconde (batterie).
                                requestAnalysis(200, fast = false)
                                val p = lastContentPkg
                                if (p != null && p != currentPackage && diagOn()) Log.d(DIAG_TAG, "contenu change dans $p (devant : $currentPackage)")
                                if (p != null && p in BROWSERS) checkBrowserUrl(p, throttled = true)
                            }
                        }
                    }
                }
                AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> {
                    if (pkg in MESSAGING) return
                    // L'evenement peut etre recycle apres ce retour : on en garde une copie, et la question
                    // posee a l'appli (quel champ ?) part du fil focus-a11y, pas du fil principal.
                    val copy = AccessibilityEvent(e)
                    ctl.post { safely { scheduleTextCheck(pkg, copy.source, copy.text?.joinToString(" ")) } }
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "event", t)
        }
    }

    private fun onWindowStateChanged(eventPkg: String) {
        layoutStamp++
        val active = rootInActiveWindow?.packageName?.toString() ?: eventPkg
        val ws = try {
            windows
        } catch (_: Throwable) {
            emptyList()
        }
        val dialog = dialogOnTop(ws)
        if (diagOn()) Log.d(DIAG_TAG, "fenetre : $eventPkg (active=$active dialog=$dialog blurs=${overlays.hasBlurs()})")
        if (active == packageName || active in IGNORED) {
            // Plein ecran (Focus lui-meme, volet de notifications, ecran de verrouillage...) : plus de calques.
            // Petit dialogue systeme par-dessus une appli (permission, "ne repond pas") : l'appli reste
            // visible dessous, on garde ses flous et on continue de l'analyser.
            if (dialog || active in SHEETS) requestAnalysis(100, fast = true) else clearScreenOverlays("fenetre plein ecran de $active")
            return
        }
        if (active != currentPackage && (dialog || active in SHEETS)) {
            // Menu, feuille de partage ou dialogue d'une autre appli : meme chose.
            if (checkBlockedApp(active)) return
            requestAnalysis(100, fast = true)
            return
        }
        cleanStreak = 0
        if (active != currentPackage) {
            currentPackage = active
            lastSignature = null
            lastPositiveRect = null
            clearScreenOverlays("passage a $active")
        } else if (eventPkg == active && !dialog) {
            // (Un menu qui s'ouvre ne fait pas bouger la page dessous.)
            releaseSticky()
            onLayoutChanged()
        }
        if (checkBlockedApp(active)) return
        if (active in BROWSERS) checkBrowserUrl(active, throttled = false)
        requestAnalysis(100, fast = true)
    }

    /** Fenetres ajoutees / retirees (volet, menu, dialogue, multi-fenetre). */
    private fun onWindowsChanged() {
        layoutStamp++
        val ws = try {
            windows
        } catch (_: Throwable) {
            emptyList()
        }
        if (Build.VERSION.SDK_INT < 34) {
            // Un menu ou un dialogue qui s'ouvre ne fait pas bouger la page dessous : ses flous restent valables.
            if (!dialogOnTop(ws)) onLayoutChanged()
        } else if (shown.isNotEmpty() || overlays.isShieldShown()) {
            leftPageCheck(ws)
        }
        cleanStreak = 0
        requestAnalysis(150, fast = true)
    }

    /**
     * Une autre appli couvre maintenant l'ecran (retour a l'accueil, applis recentes) : les flous de la page qu'on
     * quitte sont retires tout de suite. (Jusqu'a la 1.4 : bouclier flou plein ecran par-dessus l'animation de
     * sortie, puis flous restes en place jusqu'a l'annonce de la nouvelle appli.)
     */
    private fun leftPageCheck(known: List<AccessibilityWindowInfo>? = null) {
        val ws = known ?: try {
            windows
        } catch (_: Throwable) {
            emptyList()
        }
        val top = pickTargetWindow(ws)
        val gone = shownWindowId != -1 && ws.none { it.id == shownWindowId }
        val other = top != null && top.pkg != shownPkg && top.pkg != packageName && top.pkg !in SHEETS && coversScreen(top.window)
        if (diagOn()) Log.d(DIAG_TAG, "fenetres : devant=${top?.pkg} floutee=$shownPkg partie=$gone autre=$other")
        if (gone || other) clearScreenOverlays("une autre fenetre couvre la page (${top?.pkg})")
    }

    private fun onScrolled(pkg: String, cls: String, windowId: Int, dx: Int, dy: Int, at: Long, ev: AccessibilityEvent?) {
        // Defilement dans une autre appli que celle au premier plan (seconde moitie d'un ecran partage, clavier,
        // discussion d'une fenetre flottante) : la page analysee n'a pas bouge. Ni bouclier ni flous decales.
        val front = currentPackage
        if (diagOn()) Log.d(DIAG_TAG, "defilement dans $pkg : $cls dx=$dx dy=$dy (blurs=${overlays.hasBlurs()} sticky=${sticky != null})")
        if (front != null && pkg != front) {
            requestAnalysis(0, fast = true)
            return
        }
        // Chemin non renseigne (-1, -1 : pages web) ou toujours nul (anciennes listes ListView / GridView).
        val unknown = (dx == -1 && dy == -1) || (dx == 0 && dy == 0 && (cls.contains("ListView") || cls.contains("GridView")))
        if (dx == 0 && dy == 0 && !unknown) {
            // La liste annonce un defilement de zero : son contenu a change (vignettes chargees), rien n'a bouge.
            requestAnalysis(100, fast = true)
            return
        }
        val prevScrollAt = lastScrollAt
        lastScrollAt = SystemClock.uptimeMillis()
        layoutStamp++
        scrolledSinceLastAnalysis = true
        scrolledSinceLastPositive = true
        cleanStreak = 0
        // Video suivante (TikTok, Reels) ou page qui defile : la video floutee n'est plus la meme.
        releaseSticky()
        if (unknown || Build.VERSION.SDK_INT < 34) {
            // On ne sait pas de combien la page a bouge : bouclier le temps de reanalyser.
            onLayoutChanged()
        } else {
            // Les flous suivent leur image. (Jusqu'a la 1.4 : bouclier flou sur tout l'ecran a chaque defilement,
            // tant qu'il restait un flou affiche.)
            lastLayoutChangeAt = lastScrollAt
            lastStepPx = abs(dx) + abs(dy)
            track.add(at, dx, dy, scrollAreaOf(windowId, cls, dx, dy, ev))
            if (CURTAIN_ON && shown.any { it.follows }) {
                curtainUntil = lastScrollAt + CURTAIN_MS
                overlays.extendCurtain(curtainUntil)
            }
            overlays.onScroll()
            ctl.removeCallbacks(scrollEnd)
            ctl.postDelayed(scrollEnd, SCROLL_END_MS)
            // Rien ne tourne pendant que la page bouge (ni capture, ni IA, ni question a l'appli) : les flous deja
            // poses suivent leur image, et une analyse lancee avant l'arret est a refaire (l'appli, occupee, ne decrit
            // plus ses vignettes : mesure sur le S23+, 0,3 s d'attente pour rien, puis une analyse incomplete).
            if (lastStepPx <= 4) {
                // Fin d'un elan : la page ne bouge presque plus, inutile d'attendre le pas suivant.
                ctl.removeCallbacks(scrollEnd)
                scrollEnd.run()
                return
            }
            if (lastStepPx >= 2 * slowStepPx) lastFastStepAt = lastScrollAt
            if (lastScrollAt - lastFastStepAt >= SLOW_SCROLL_EVERY_MS && lastScrollAt - lastShotAt >= SLOW_SCROLL_EVERY_MS) {
                // Page qui glisse doucement depuis un moment sans s'arreter (on lit en faisant defiler) : un regard de
                // temps en temps, sans rien demander a l'appli. (Pas dans la fin d'un elan : mesure sur le S23+, ces
                // analyses-la, incompletes, retardaient d'une seconde celle de la page arretee.)
                holdAnalysisUntil = 0L
                requestAnalysis(0, fast = true)
                return
            }
            holdAnalysisUntil = lastScrollAt + SCROLL_END_MS - 10
            return
        }
        requestAnalysis(0, fast = true)
    }

    /** Le defilement vient de s'arreter : la page est analysee tout de suite. */
    private val scrollEnd = Runnable {
        safely {
            holdAnalysisUntil = 0L
            lastStepPx = 0
            if (analysisRunning && analysisStartedAt - lastScrollAt < SCROLLING_MS) {
                // L'analyse en cours a ete prise en plein mouvement, sans les images de l'appli : elle serait a
                // refaire. On n'attend pas qu'elle finisse (le fil d'analyse l'abandonne au passage suivant).
                analysisEpoch++
                analysisRunning = false
            }
            lastSignature = null
            requestAnalysis(0, fast = true)
        }
    }

    /** Zone a l'ecran de la liste qui defile (demandee a l'appli au premier pas, puis gardee tant qu'elle defile). */
    private fun scrollAreaOf(windowId: Int, cls: String, dx: Int, dy: Int, ev: AccessibilityEvent?): Box? {
        val now = SystemClock.uptimeMillis()
        val key = "$windowId/$cls/${if (dy != 0) "v" else "h"}"
        if (key != scrollAreaKey || now - scrollAreaAt > SCROLL_AREA_MS) {
            scrollAreaKey = key
            scrollArea = try {
                ev?.source?.let { n ->
                    val r = Rect()
                    n.getBoundsInScreen(r)
                    if (r.width() > 0 && r.height() > 0) Box(r.left, r.top, r.right, r.bottom) else null
                }
            } catch (_: Throwable) {
                null
            }
        }
        scrollAreaAt = now
        return scrollArea
    }

    /** La page a bouge : les flous ne sont plus a la bonne place. */
    private fun onLayoutChanged() {
        lastLayoutChangeAt = SystemClock.uptimeMillis()
        if (!overlays.hasBlurs()) return
        if (diagOn()) Log.d(DIAG_TAG, "bouclier : la page change")
        if (Build.VERSION.SDK_INT >= 34) {
            // Bouclier flou plein ecran le temps de reanalyser (la capture de fenetre ne le voit pas).
            overlays.showShield()
        } else {
            // Android 11-13 : la capture verrait nos calques ; on les retire et on reanalyse aussitot.
            // (Sauf quand la page vient de revenir : ses flous viennent d'etre remis, l'ecran finit de se redessiner.)
            if (SystemClock.uptimeMillis() < keepBlursUntil) return
            dropBlurs()
            lastSignature = null
        }
    }

    // --- Analyse d'image ---

    /**
     * `fast` : defilement, changement d'ecran (au plus vite) ; sinon animation / contenu qui bouge,
     * limite a une analyse par seconde (puis moins) pour la batterie.
     * Une demande rapide avance une analyse deja prevue pour plus tard.
     */
    private fun requestAnalysis(delayMs: Long, fast: Boolean = true) {
        if (analysisRunning) {
            rerunRequested = true
            rerunFast = rerunFast || fast
            return
        }
        if (!screenOn) return
        val now = SystemClock.uptimeMillis()
        // (La fin du defilement relance l'analyse : voir scrollEnd.)
        if (now < holdAnalysisUntil) return
        val minGap = if (fast) minShotInterval else max(contentInterval(), minShotInterval)
        val due = now + max(delayMs, minGap - (now - lastShotAt)).coerceAtLeast(0)
        if (analysisScheduled) {
            if (due >= analysisDueAt) return
            ctl.removeCallbacks(analyzeNow)
        }
        analysisScheduled = true
        analysisDueAt = due
        ctl.postDelayed(analyzeNow, due - now)
    }

    /** Ecart entre deux analyses d'un contenu qui bouge tout seul : 1 s, puis jusqu'a 2 s tant que rien n'est trouve. */
    private fun contentInterval(): Long = when {
        // Debut d'une video TikTok : une analyse par seconde, puis le rythme normal (batterie).
        currentPackage in FULLSCREEN_FEEDS && SystemClock.uptimeMillis() - lastScrollAt < FRESH_VIDEO_MS -> CONTENT_SHOT_INTERVAL
        cleanStreak >= 8 -> CONTENT_SHOT_INTERVAL_MAX
        cleanStreak >= 4 -> (CONTENT_SHOT_INTERVAL + CONTENT_SHOT_INTERVAL_MAX) / 2
        else -> CONTENT_SHOT_INTERVAL
    }

    private fun rerunIfRequested() {
        if (!rerunRequested) return
        rerunRequested = false
        val fast = rerunFast
        rerunFast = false
        requestAnalysis(0, fast)
    }

    private val analyzeNow = Runnable {
        analysisScheduled = false
        try {
            startAnalysis()
        } catch (t: Throwable) {
            analysisRunning = false
            Log.w(TAG, "analyse", t)
        }
    }

    private fun startAnalysis() {
        if (!Store.protectionEnabled || analysisRunning || instance == null || !screenOn) return
        if (keyguard.isKeyguardLocked) {
            clearScreenOverlays("ecran verrouille")
            return
        }
        val det = detector ?: return
        val ws = try {
            windows
        } catch (_: Throwable) {
            emptyList()
        }
        val top = pickTargetWindow(ws)
        val usable = top?.takeIf { it.pkg != packageName && it.pkg !in IGNORED }
        // Ecran partage, fenetre flottante, image dans l'image : les autres applis visibles sont analysees a leur
        // tour, une par seconde (avant, seule la fenetre active l'etait, et l'autre moitie de l'ecran jamais).
        val sides = sideTargets(ws, usable)
        val primary = usable?.let { p ->
            val above = sides.filter { it.window.layer > p.window.layer && Rect.intersects(it.bounds, p.bounds) }.map { it.bounds }
            if (above.isEmpty()) p else Target(p.windowId, p.bounds, p.pkg, p.window, p.overlay, covered = above)
        }
        updateSides(sides, primary)
        val wantSide = sideWanted && sides.isNotEmpty()
        sideWanted = false
        val target = when {
            wantSide || (primary == null && sides.isNotEmpty()) -> {
                // (Plus de fenetre principale a analyser : ses flous n'ont plus lieu d'etre.)
                if (primary == null && shown.isNotEmpty()) dropBlurs()
                sides[Math.floorMod(sideTurn++, sides.size)]
            }
            primary != null -> primary
            else -> {
                // Petit dialogue modal par-dessus une appli ("ne repond pas", permission) ou feuille du systeme
                // (partage) : Android ne laisse plus lire l'appli dessous, mais elle reste visible. On garde ses
                // flous plutot que de la devoiler.
                if (!dialogOnTop(ws) && top?.pkg !in SHEETS) clearScreenOverlays("pas d'appli a analyser (${top?.pkg})")
                return
            }
        }
        if (!target.side) resumeBlurs(target)
        val epoch = ++analysisEpoch
        analysisPageEpoch = pageEpoch
        val now = SystemClock.uptimeMillis()
        analysisRunning = true
        analysisStartedAt = now
        lastShotAt = now
        if (!target.side) lastPrimaryShotAt = now
        val scrolled = !target.side && scrolledSinceLastAnalysis
        if (!target.side) scrolledSinceLastAnalysis = false
        capture(target) { shot, error, code ->
            if (epoch != analysisEpoch) {
                // Reponse arrivee apres l'abandon de cette analyse.
                closeQuietly(shot)
                return@capture
            }
            if (shot == null) {
                analysisRunning = false
                // La prochaine capture doit encore savoir que la page a defile.
                scrolledSinceLastAnalysis = scrolledSinceLastAnalysis || scrolled
                // Jamais de bouclier bloque apres un echec de capture.
                overlays.hideShield()
                when (error) {
                    ERR_SECURE -> if (!target.side) onSecureWindow(target)
                    ERR_INTERVAL -> {
                        slowDownShots()
                        requestAnalysis(minShotInterval)
                    }
                    // Autre refus (fenetre disparue entre-temps, erreur du systeme) : nouvel essai a la prochaine
                    // analyse. S'il se repete, l'ecran Diagnostic le dit : sinon rien ne signalerait que plus rien
                    // n'est analyse.
                    else -> {
                        captureFailures++
                        if (captureFailures == 3 || captureFailures % 30 == 0) {
                            Log.w(TAG, "Capture d'ecran refusee par Android (code $code, $captureFailures fois de suite)")
                        }
                        if (captureFailures >= 3) Store.captureError = "code $code, $captureFailures fois de suite"
                    }
                }
                rerunIfRequested()
                return@capture
            }
            if (captureFailures > 0) {
                captureFailures = 0
                Store.captureError = null
            }
            shotSucceeded()
            val h = work
            if (h == null || !h.post { analyzeOnWorker(det, shot, target, scrolled, epoch, now) }) {
                closeQuietly(shot)
                analysisRunning = false
            }
        }
    }

    private fun closeQuietly(shot: Shot?) {
        try {
            shot?.buffer?.close()
        } catch (_: Throwable) {
        }
    }

    /** Capture refusee car trop rapprochee de la precedente : certains Android n'en acceptent qu'une par seconde. */
    private fun slowDownShots() {
        minShotInterval = min(MAX_SHOT_INTERVAL, minShotInterval + 150)
        shotsSinceSlowDown = 0
    }

    /** Apres une longue serie de captures acceptees, on retente un rythme un peu plus rapide. */
    private fun shotSucceeded() {
        if (minShotInterval > MIN_SHOT_INTERVAL && ++shotsSinceSlowDown >= 30) {
            minShotInterval = max(MIN_SHOT_INTERVAL, minShotInterval - 50)
            shotsSinceSlowDown = 0
        }
    }

    /**
     * Autres applis visibles en meme temps que la fenetre principale : seconde moitie d'un ecran partage, fenetre
     * flottante, image dans l'image. (Un menu ou un dialogue de la meme appli, pose sur elle, n'en fait pas partie.)
     */
    private fun sideTargets(ws: List<AccessibilityWindowInfo>, primary: Target?): List<Target> {
        val apps = ws.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        if (apps.size < 2) return emptyList()
        val out = ArrayList<Target>()
        for (w in apps) {
            if (primary != null && w.id == primary.windowId) continue
            val r = Rect()
            w.getBoundsInScreen(r)
            if (r.width() < 200 || r.height() < 150) continue
            val pkg = try {
                w.root?.packageName?.toString()
            } catch (_: Throwable) {
                null
            } ?: continue
            if (pkg == packageName || pkg in IGNORED) continue
            if (primary != null && pkg == primary.pkg && Rect.intersects(r, primary.bounds)) continue
            // Applis posees par-dessus celle-ci : ce qu'elles cachent n'est pas a flouter.
            val above = apps.filter { it.id != w.id && it.layer > w.layer }
                .map { o -> Rect().also { o.getBoundsInScreen(it) } }
                .filter { Rect.intersects(it, r) }
            out += Target(w.id, r, pkg, w, overlay = false, side = true, covered = above)
        }
        return out
    }

    /** Suit les fenetres secondaires : flous des fenetres disparues retires, minuteur lance ou laisse s'eteindre. */
    private fun updateSides(sides: List<Target>, primary: Target?) {
        val live = sides.map { it.windowId }.toSet()
        var changed = sideBlurs.keys.retainAll(live)
        sideSignatures.keys.retainAll(live)
        // La fenetre principale d'avant est passee sur le cote (on a touche l'autre moitie de l'ecran) : ses flous
        // la suivent, au lieu d'etre retires par l'analyse de la nouvelle fenetre principale.
        if (shown.isNotEmpty() && shownWindowId in live && shownWindowId != primary?.windowId) {
            sideBlurs[shownWindowId] = pageBlurs().mapNotNull { pinned(it) }
            shown = emptyList()
            menuShown = emptyList()
            changed = true
        }
        // Et l'inverse : une fenetre secondaire devenue principale.
        if (primary != null) {
            sideBlurs.remove(primary.windowId)?.let {
                if (shown.isEmpty()) {
                    shown = it
                    shownPkg = primary.pkg
                    shownWindowId = primary.windowId
                }
                changed = true
            }
        }
        if (changed) refreshBlurs()
        hasSides = sides.isNotEmpty()
        if (hasSides) scheduleSide()
    }

    private val sideTick = Runnable {
        sidePosted = false
        if (screenOn && hasSides) {
            sideWanted = true
            requestAnalysis(0, fast = true)
            scheduleSide()
        }
    }

    private fun scheduleSide() {
        if (sidePosted) return
        sidePosted = true
        ctl.postDelayed(sideTick, SIDE_MS)
    }

    /** Resultat de l'analyse d'une fenetre secondaire : seulement ses flous (ni bouclier, ni ecran noir). */
    private fun onSideAnalysis(a: Analysis?, epoch: Int) {
        if (epoch != analysisEpoch) return
        analysisRunning = false
        try {
            if (a == null || a.unchanged || !Store.protectionEnabled || instance == null || !screenOn) return
            if (analysisPageEpoch != pageEpoch) return
            val id = a.target.windowId
            a.signature?.let { sideSignatures[id] = it }
            if (a.items.isEmpty()) {
                if (sideBlurs.remove(id) != null) refreshBlurs()
                return
            }
            sideBlurs[id] = a.items
            refreshBlurs()
            Store.lastDetection = a.reason
            Store.lastDetectionAt = System.currentTimeMillis()
            val fresh = countNewBlurs(a.items, a.printWidth)
            Log.i(TAG, "Flou : ${a.items.size} zone(s) dont $fresh nouvelle(s) dans ${a.target.pkg}, fenetre secondaire (${a.reason})")
            if (fresh > 0 && registerPositive(a.target.pkg)) blockAndGoHome(OverlayManager.Kind.REPEAT)
        } finally {
            rerunIfRequested()
        }
    }

    private fun pickTargetWindow(ws: List<AccessibilityWindowInfo>): Target? {
        val apps = ws.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        val top = apps.firstOrNull { it.isActive } ?: apps.firstOrNull { it.isFocused } ?: apps.maxByOrNull { it.layer } ?: return null
        // Menu, dialogue ou feuille de partage par-dessus une appli : on analyse l'appli dessous,
        // qui reste visible (souvent avec l'image) ; sinon ses flous disparaitraient.
        val under = appUnderDialog(ws, top)
        val w = under ?: top
        val r = Rect()
        w.getBoundsInScreen(r)
        if (r.width() < 64 || r.height() < 64) return null
        val pkg = try {
            w.root?.packageName?.toString()
        } catch (_: Throwable) {
            null
        } ?: currentPackage ?: return null
        // Menu ou dialogue seul visible (Android cache l'appli dessous tant qu'il est ouvert).
        val overlay = under == null && apps.size == 1 && !coversScreen(w)
        return Target(w.id, r, pkg, w, overlay)
    }

    private val screenArea: Long by lazy {
        val b = getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
        b.width().toLong() * b.height()
    }

    /** La fenetre couvre presque tout l'ecran (appli, volet, ecran de verrouillage). */
    private fun coversScreen(w: AccessibilityWindowInfo): Boolean {
        val r = Rect()
        w.getBoundsInScreen(r)
        return r.width().toLong() * r.height() >= screenArea * 8 / 10
    }

    /**
     * Petite fenetre au premier plan (dialogue, menu, feuille de partage, "ne repond pas") : ce qui est
     * dessous reste visible. Faux pour le volet de notifications, l'ecran de verrouillage ou une appli
     * plein ecran, et pour nos propres calques.
     */
    private fun dialogOnTop(ws: List<AccessibilityWindowInfo>): Boolean {
        val active = ws.firstOrNull { it.isActive } ?: return false
        return active.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY && !coversScreen(active)
    }

    /**
     * Petite fenetre au premier plan par-dessus une appli plein ecran : renvoie la fenetre de cette appli,
     * qui reste visible dessous (null si Android ne la montre pas, ex. dialogue systeme modal).
     */
    private fun appUnderDialog(ws: List<AccessibilityWindowInfo>, top: AccessibilityWindowInfo?): AccessibilityWindowInfo? {
        if (top == null || coversScreen(top)) return null
        return ws.filter { it.id != top.id && it.type == AccessibilityWindowInfo.TYPE_APPLICATION && coversScreen(it) }
            .maxByOrNull { it.layer }
    }

    private fun capture(t: Target, cb: (Shot?, Int, Int) -> Unit) {
        val callback = { origin: Rect ->
            object : TakeScreenshotCallback {
                override fun onSuccess(result: ScreenshotResult) {
                    cb(Shot(result.hardwareBuffer, result.colorSpace, origin), 0, 0)
                }

                override fun onFailure(errorCode: Int) {
                    val err = when {
                        Build.VERSION.SDK_INT >= 34 && errorCode == ERROR_TAKE_SCREENSHOT_SECURE_WINDOW -> ERR_SECURE
                        errorCode == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT -> ERR_INTERVAL
                        else -> ERR_OTHER
                    }
                    cb(null, err, errorCode)
                }
            }
        }
        if (Build.VERSION.SDK_INT >= 34) {
            // Android 14+ : capture de la seule fenetre de l'appli, sans nos calques.
            // (En cas d'echec ponctuel, on reessaie simplement a la prochaine analyse.)
            takeScreenshotOfWindow(t.windowId, ctlExecutor, callback(Rect(t.bounds)))
        } else {
            // Android 11-13 : capture de l'ecran entier, nos flous restent affiches (rien ne transparait) ;
            // ils ne sont retires que quand la page bouge (voir onLayoutChanged / onAnalysis).
            val display = getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
            takeScreenshot(Display.DEFAULT_DISPLAY, ctlExecutor, callback(Rect(display)))
        }
    }

    /** Renvoie le resultat d'analyse sur le fil focus-a11y. */
    private fun deliver(a: Analysis?, epoch: Int, side: Boolean) {
        ctl.post { if (side) onSideAnalysis(a, epoch) else onAnalysis(a, epoch) }
    }

    private fun analyzeOnWorker(det: NsfwDetector, shot: Shot, t: Target, scrolled: Boolean, epoch: Int, capturedAt: Long) {
        // Analyse abandonnee pendant que cette capture attendait son tour : inutile de la calculer.
        if (epoch != analysisEpoch) {
            closeQuietly(shot)
            return
        }
        workerBusy = true
        try {
            analyzeShot(det, shot, t, scrolled, epoch, capturedAt)
        } finally {
            workerBusy = false
        }
    }

    private fun analyzeShot(det: NsfwDetector, shot: Shot, t: Target, scrolled: Boolean, epoch: Int, capturedAt: Long) {
        var soft: Bitmap? = null
        var hw: Bitmap? = null
        try {
            hw = Bitmap.wrapHardwareBuffer(shot.buffer, shot.colorSpace)
            soft = hw?.copy(Bitmap.Config.ARGB_8888, false)
        } catch (e: Throwable) {
            Log.w(TAG, "copie", e)
        } finally {
            // (Meme si la copie echoue, faute de memoire : la capture est rendue tout de suite.)
            try {
                hw?.recycle()
            } catch (_: Throwable) {
            }
            closeQuietly(shot)
        }
        val bmp = soft
        if (bmp == null) {
            Log.w(TAG, "Capture illisible")
            deliver(null, epoch, t.side)
            return
        }
        try {
            val sx = shot.origin.width().toFloat() / bmp.width
            val sy = shot.origin.height().toFloat() / bmp.height
            fun toBmp(r: Rect) = Box(
                ((r.left - shot.origin.left) / sx).toInt(), ((r.top - shot.origin.top) / sy).toInt(),
                ((r.right - shot.origin.left) / sx).toInt(), ((r.bottom - shot.origin.top) / sy).toInt(),
            )
            fun toScreen(b: Box) = Rect(
                (shot.origin.left + b.left * sx).toInt(), (shot.origin.top + b.top * sy).toInt(),
                (shot.origin.left + b.right * sx).toInt(), (shot.origin.top + b.bottom * sy).toInt(),
            )
            val frame = Box(0, 0, bmp.width, bmp.height)
            val win = toBmp(t.bounds).intersect(frame)
            if (win == null || win.width < 32 || win.height < 32) {
                deliver(null, epoch, t.side)
                return
            }

            // Ecran identique a la derniere image vraiment analysee : rien a refaire.
            val grid = if (win.width > win.height) screenGridWide else screenGridTall
            val sig = grid.luma(bmp, win.toRect())
            // Fenetre en partie transparente (feuille qui monte du bas, dialogue plein ecran) : la capture d'une
            // fenetre ne contient qu'elle, ce qui est transparent laisse voir la page d'en dessous.
            val seeThrough = Build.VERSION.SDK_INT >= 34 && grid.translucentShare() >= SEE_THROUGH_SHARE
            val prev = if (t.side) sideSignatures[t.windowId] else lastSignature
            val sameWindow = if (t.side) prev != null else t.windowId == lastAnalysisWindowId
            if (!scrolled && sameWindow && prev != null && sameScreen(sig, prev)) {
                Log.v(TAG, "Ecran identique : analyse sautee")
                deliver(
                    Analysis(t, emptyList(), null, false, false, null, sig, true, scrolled, null, null, capturedAt, false, bmp.width, seeThrough),
                    epoch, t.side,
                )
                return
            }
            val sceneChange = !sameWindow || prev == null || changedShare(sig, prev) > 0.5f

            // Les zones gardees en memoire ne valent que pour la meme fenetre, capturee a la meme taille.
            val scope = MemoScope(t.windowId, bmp.width, bmp.height)
            if (scope != memoScope) {
                regionMemo.clear()
                faceMemo.clear()
                movedMemo.clear()
                memoScope = scope
            }
            val reusedBefore = regionMemo.reused
            val computedBefore = regionMemo.computed

            // Meme analyse que le banc d'essai PC (module core) : carres + petites images, double verification.
            val diag = diagOn()
            val t0 = SystemClock.elapsedRealtime()
            val upNow = SystemClock.uptimeMillis()
            val faces = faceModel
            /** Diagnostic : detections brutes de chaque zone passee dans l'IA. */
            val rawByRegion = if (diag) LinkedHashMap<Box, List<Detection>>() else null
            var aiMs = 0L
            val movedBefore = movedMemo.reused
            // Page nouvelle (elle vient de defiler, ou l'ecran n'a plus rien a voir avec le precedent) : l'IA se presse,
            // sauf en economie d'energie ou quand le telephone chauffe (voir `economy`).
            val hurry = (scrolled || sceneChange) && !economy
            val regionDetector = RegionDetector { region ->
                // Analyse abandonnee entre-temps : on laisse la place a la suivante.
                if (epoch != analysisEpoch) throw Abandoned()
                // Zone aux pixels inchanges depuis son dernier calcul : meme entree, meme resultat, pas de calcul.
                val pixelsOf = regionGrid.rgb(bmp, region.toRect())
                regionMemo.get(region, pixelsOf) {
                    // Meme vignette qu'avant le defilement, a une autre place : son resultat est repris, deplace.
                    movedMemo.find(region, pixelsOf) ?: det.detect(bmp, region, hurry).also { aiMs += det.lastInferenceMs }
                }.also { d ->
                    movedMemo.put(region, pixelsOf, d)
                    rawByRegion?.put(region, d)
                }
            }
            // Page qui bouge encore : l'appli, occupee a defiler, repondrait lentement et a moitie. On ne lui demande rien.
            val moving = upNow - lastScrollAt < SCROLLING_MS && lastStepPx > 4
            val stamp = layoutStamp
            val kept = nodeCache?.takeIf {
                nodeCacheWindowId == t.windowId && nodeCacheStamp == stamp &&
                    upNow - nodeCacheAt < (if (sceneChange) NODE_CACHE_SCENE_MS else NODE_CACHE_MS)
            }
            // (La page reste "page de maillots" quelques secondes apres le dernier ecran qui le disait : la video
            // ouverte depuis la recherche n'affiche plus le champ de recherche.)
            val swimwearRecently = !t.side && swimwearWindowId == t.windowId && upNow - swimwearAt < SWIMWEAR_MEMORY_MS
            val walk = when {
                moving -> Walk(emptyList(), cut = true, swimwear = swimwearRecently, ms = 0)
                kept != null -> kept
                else -> {
                    val asked = try {
                        walker.submit(Callable { collectImageNodes(t.window, NODE_WALK_MS) })
                    } catch (_: Throwable) {
                        null
                    }
                    // Pendant que l'appli repond, l'IA fait deja les carres qui couvrent la fenetre (gardes en
                    // memoire : l'analyse ci-dessous les reprend tels quels).
                    if (asked != null) for (r in ScreenAnalyzer.regions(win, emptyList())) regionDetector.detect(r)
                    val got = if (asked == null) {
                        // (Fil indisponible : on demande ici meme, comme avant.)
                        collectImageNodes(t.window, NODE_WALK_MS)
                    } else {
                        try {
                            asked.get(NODE_WALK_MS + 200, TimeUnit.MILLISECONDS)
                        } catch (_: Throwable) {
                            asked.cancel(true)
                            null
                        } ?: Walk(emptyList(), cut = true, swimwear = swimwearRecently, ms = NODE_WALK_MS)
                    }
                    nodeCache = if (got.cut) null else got
                    nodeCacheWindowId = t.windowId
                    nodeCacheStamp = stamp
                    nodeCacheAt = upNow
                    got
                }
            }
            val nodeBoxes = walk.nodes
            val nodes = nodeBoxes.map { ScreenNode(toBmp(it.rect), it.video) }
            val faceGender = faces?.let { m ->
                FaceGender { face ->
                    val crop = FaceRefiner.cropFor(face).intersect(frame)
                    if (crop == null) null else faceMemo.get(face, faceGrid.rgb(bmp, crop.toRect())) { m.maleProbability(bmp, face) }
                }
            }
            // Page de maillots : un texte de la page le dit (recherche "maillot de bain", #bikini), ou les regles
            // habituelles y trouvent deja deux images a flouter. Les regles y jugent alors un corps sans visage sur
            // comme celui d'une femme (voir NsfwRules.swimwearPage). Jamais ailleurs.
            val rules = NsfwRules.config
            val said = walk.swimwear
            var swimwear = said || swimwearRecently
            var result = ScreenAnalyzer.analyze(win, nodes, regionDetector, faceGender, if (swimwear) NsfwRules.swimwearPage(rules) else rules)
            if (!swimwear && !t.side && result.blurBoxes.size >= 2) {
                // (Les passages de l'IA sont en memoire : seules les regles sont rejouees.)
                swimwear = true
                result = ScreenAnalyzer.analyze(win, nodes, regionDetector, faceGender, NsfwRules.swimwearPage(rules))
            }
            // La page le dit elle-meme, ou on y trouve encore quelque chose a flouter : elle le reste.
            if (!t.side && (said || (swimwear && result.nsfw))) {
                swimwearWindowId = t.windowId
                swimwearAt = upNow
            }
            val elapsed = SystemClock.elapsedRealtime() - t0
            val moved = (movedMemo.reused - movedBefore).toInt()
            val reused = regionMemo.reused - reusedBefore + moved
            val computed = regionMemo.computed - computedBefore - moved
            // Sans les images de l'appli (page en mouvement), chaque detection prend la forme d'une vignette de la grille.
            val blurBoxes = if (walk.cut && nodeBoxes.isEmpty()) cellBoxes(result.hits, win, t) else result.blurBoxes
            Log.d(TAG, "Analyse : $elapsed ms (IA $aiMs${if (hurry) ", pressee" else ""}${if (swimwear) ", page de maillots" else ""}), $computed passage(s) + $reused repris dont $moved deplaces, ${nodes.size} images en ${walk.ms} ms, ${blurBoxes.size} flou(s), ${SystemClock.uptimeMillis() - capturedAt} ms depuis la capture")
            Store.analysesCount++
            Store.computedRegions += computed
            Store.reusedRegions += reused
            Store.avgInferenceMs = if (Store.avgInferenceMs == 0f) elapsed.toFloat() else Store.avgInferenceMs * 0.9f + elapsed * 0.1f
            Store.lastAnalysisAt = System.currentTimeMillis()
            if (result.rejected > 0) Store.rejectedCount += result.rejected

            val pixels = PixelSource { x, y -> bmp.getPixel(x, y) }
            // Video ou photo plein ecran : la plus grande image de l'ecran qui couvre une bonne part de la fenetre (lecteur
            // de TikTok, Reels, Shorts, photo ouverte). Dans TikTok, sans image connue, toute la
            // fenetre. Une detection dedans floute toute la video : avant, seule la zone detectee l'etait, un peu
            // agrandie, et le reste du corps (qui bouge) restait visible a cote du flou.
            val media = mediaOf(t, win, nodes, scrolled)
            val mediaBlur = media?.let { shrink(bmp, it.toRect(), BlurStrength.MEDIA_SHRINK, BlurStrength.MEDIA_SMOOTH) }
            // (Une vignette d'une grille de resultats reste floutee seule : seul ce qui n'est dans aucune petite image
            // de l'ecran devient la video entiere.)
            fun ofSmallImage(b: Box) = nodes.any { n ->
                n.box.area < win.area * MEDIA_SHARE && (n.box.contains(b) || n.box.iou(b) > 0.8f)
            }
            val inMedia = if (media == null) emptyList() else blurBoxes.filter { media.contains(it.centerX, it.centerY) && !ofSmallImage(it) }
            val boxes = if (inMedia.isEmpty()) blurBoxes else listOf(media!!) + (blurBoxes - inMedia.toSet()).filter { !media.contains(it) }
            val items = boxes.mapNotNull { b ->
                val rect = toScreen(b)
                // (Zone cachee par une autre appli posee sur cette fenetre : un flou la recouvrirait pour rien.)
                if (b.width < 4 || b.height < 4 || t.covered.any { mostlyInside(rect, it) }) {
                    null
                } else {
                    val prints = result.hits.filter { b.contains(it.cx.toInt(), it.cy.toInt()) }.mapNotNull { HitPrints.of(pixels, it, frame) }
                    val small = if (b == media && mediaBlur != null) mediaBlur else shrink(bmp, b.toRect(), BlurStrength.IMAGE_SHRINK, BlurStrength.IMAGE_SMOOTH)
                    // Une vignette ou une photo suit le defilement de sa page ; la video plein ecran reste couverte.
                    val follows = b != media && !t.side && !t.overlay && Build.VERSION.SDK_INT >= 34
                    BlurItem(rect, small, prints, capturedAt, follows)
                }
            }
            val firstBox = blurBoxes.firstOrNull()
            val regionSig = firstBox?.let { if (it.width >= 8 && it.height >= 8) spotGrid.luma(bmp, it.toRect()) else null }
            // Image du bouclier : il n'existe que sur Android 14+.
            val shield = if (Build.VERSION.SDK_INT >= 34) shrink(bmp, win.toRect(), BlurStrength.SHIELD_SHRINK, BlurStrength.SHIELD_SMOOTH) else null
            if (diag) {
                Log.d(DIAG_TAG, "analyse ${t.pkg} : ${elapsed} ms, flous=${boxes.joinToString { "[${it.left},${it.top},${it.right},${it.bottom}]" }} " +
                    "video=${media?.let { "[${it.left},${it.top},${it.right},${it.bottom}]" }} retenu=${result.hits.joinToString { "%s %.2f".format(it.label, it.score) }}")
                saveDiag(bmp, t, shot.origin, win, nodeBoxes, nodes, rawByRegion.orEmpty(), result, boxes, media, elapsed, swimwear)
            }
            deliver(
                Analysis(
                    t, items, result.reason, result.videoHit, result.severe, shield, sig, false, scrolled,
                    regionSig, firstBox?.let { toScreen(it) }, capturedAt, sceneChange, bmp.width, seeThrough,
                    gridSeen, !walk.cut, media?.let { toScreen(it) }, mediaBlur,
                ),
                epoch, t.side,
            )
        } catch (_: Abandoned) {
            deliver(null, epoch, t.side)
        } catch (e: Throwable) {
            Log.w(TAG, "analyse", e)
            deliver(null, epoch, t.side)
        } finally {
            bmp.recycle()
        }
    }

    private fun onAnalysis(a: Analysis?, epoch: Int) {
        // Analyse abandonnee entre-temps (restee trop longtemps sans reponse) : une autre a pris le relais.
        if (epoch != analysisEpoch) return
        analysisRunning = false
        try {
            if (a == null) {
                overlays.hideShield()
                return
            }
            if (!Store.protectionEnabled || instance == null || !screenOn) return
            if (analysisPageEpoch != pageEpoch) {
                // L'appli a quitte l'ecran (ou l'ecran s'est couvert) pendant cette analyse : ce qu'elle a vu n'y est
                // plus. Nouvelle analyse, pour de bon, de ce qui est a l'ecran maintenant.
                if (diagOn()) Log.d(DIAG_TAG, "analyse d'une page quittee : ignoree")
                lastSignature = null
                rerunRequested = true
                rerunFast = true
                return
            }
            if (a.unchanged) {
                overlays.setAnalyzed(a.capturedAt)
                overlays.hideShield()
                return
            }
            val legacy = Build.VERSION.SDK_INT < 34
            if (legacy && lastLayoutChangeAt > a.capturedAt && staleStreak < 3) {
                // Android 11-13 : la page a bouge depuis la capture. Des flous poses maintenant seraient au
                // mauvais endroit et y resteraient ; on refait une capture (3 fois de suite au plus).
                staleStreak++
                lastSignature = null
                rerunRequested = true
                rerunFast = true
                return
            }
            staleStreak = 0
            // Reference = derniere image vraiment analysee (pas les captures sautees) : sinon des photos
            // qui se chargent une par une passeraient chacune pour un "petit" changement, sans analyse.
            lastAnalysisWindowId = a.target.windowId
            lastSignature = a.signature
            if (a.sceneChange) cleanStreak = 0
            // Menu ou dialogue ouvert par-dessus, feuille du systeme (partage), ou fenetre en partie transparente
            // (feuille qui monte du bas) alors que les flous affiches sont ceux d'une autre fenetre : la page
            // dessous n'a pas bouge et reste visible, ses flous restent. (Avant, une feuille plein ecran les
            // retirait : il suffisait d'ouvrir un menu pour revoir l'image.) On y ajoute seulement ce qui serait
            // dans le menu lui-meme (apercu d'une image partagee...).
            // (Fenetre transparente d'une AUTRE appli : ce n'est pas une feuille posee sur la page. L'ecran d'accueil
            // laisse voir le fond d'ecran, et gardait ainsi sur lui les flous de l'appli qu'on venait de quitter.)
            val sheetOverPage = ((a.seeThrough && a.target.pkg == shownPkg) || a.target.pkg in SHEETS) &&
                shownWindowId != a.target.windowId && pageBlurs().isNotEmpty()
            if (a.target.overlay || sheetOverPage) {
                if (a.items.isNotEmpty()) Log.i(TAG, "Flou : ${a.items.size} zone(s) dans un menu de ${a.target.pkg} (${a.reason})")
                setMenuBlurs(a.items)
                overlays.hideShield()
                return
            }
            a.frame?.let { overlays.setLastFrame(it, a.target.bounds) }
            // Android 11-13 : la capture contient nos propres flous. Tant que la page n'a pas bouge depuis qu'ils
            // sont poses, ils cachent toujours leur image : "rien trouve" ne veut pas dire qu'elle a disparu, et
            // une autre image trouvee s'ajoute aux flous au lieu de les remplacer.
            val pageStill = legacy && overlays.hasBlurs() && lastLayoutChangeAt <= blursCapturedAt
            // Page en plein defilement : les flous deja poses suivent leur image, et ceux que cette analyse n'a pas
            // retrouves (image en mouvement, a moitie sortie de l'ecran) restent jusqu'a l'analyse de la page arretee.
            // Cette analyse a-t-elle vu la page comme il faut ? Oui si la page etait arretee, ou si l'appli decrivait
            // encore ses vignettes, et si elle a eu le temps de les decrire toutes. En plein defilement rapide (et
            // une fraction de seconde apres), TikTok ne les decrit plus : l'IA ne voit alors que la page de loin, rate
            // des vignettes et ne sait pas ou elles finissent. Les flous deja poses restent, et ce qui est entre a
            // l'ecran reste sous le rideau, jusqu'a une analyse complete (3 essais de suite au plus).
            val seen = (a.capturedAt - lastScrollAt >= SCROLLING_MS || a.grid) && a.nodesOk
            incompleteStreak = if (seen || legacy) 0 else incompleteStreak + 1
            val complete = legacy || seen || incompleteStreak > 3
            val carried = if (complete) emptyList() else carriedBlurs(a)
            if (!complete) {
                // Analyse suivante pour de bon, meme si l'ecran ne change plus : sinon ces flous resteraient. Elle
                // part a l'arret du defilement (scrollEnd) ; si la page est deja arretee, tout de suite.
                lastSignature = null
                if (SystemClock.uptimeMillis() - lastScrollAt >= SCROLL_END_MS) {
                    ctl.removeCallbacks(scrollEnd)
                    ctl.postDelayed(scrollEnd, 60)
                }
            }
            if (a.items.isEmpty()) {
                if (overlays.hasBlurs() && SystemClock.uptimeMillis() < keepBlursUntil) {
                    // La page vient de revenir a l'ecran : cette capture montre peut-etre une fenetre pas encore
                    // redessinee. Les flous remis restent, et on recapture aussitot (pour de bon : sans cet oubli de
                    // l'image de reference, la nouvelle capture serait "identique" et sautee, et des flous remis sur
                    // une page qui a change entre-temps y resteraient).
                    lastSignature = null
                    blursCapturedAt = a.capturedAt
                    overlays.hideShield()
                    rerunRequested = true
                    rerunFast = true
                    return
                }
                // Capture faite pendant le defilement ou juste apres : sur TikTok, c'est souvent une image de transition
                // (page a moitie construite, video suivante pas encore affichee), jugee "rien" a tort. Avant, elle
                // retirait le flou et la video suivante restait nette une demi-seconde, le temps de l'analyse
                // suivante. On ne devoile rien sur sa foi : flous et bouclier restent, nouvelle capture aussitot.
                // (Pas pour une grille ou un fil : leurs flous suivent le defilement, et le rideau couvre ce qui entre.)
                if ((pageBlurs().any { !it.follows } || overlays.isShieldShown()) && a.capturedAt - lastScrollAt < SETTLE_MS && settleRetries < 3) {
                    settleRetries++
                    lastSignature = null
                    rerunRequested = true
                    rerunFast = true
                    if (diagOn()) Log.d(DIAG_TAG, "capture de transition ignoree ($settleRetries)")
                    return
                }
                settleRetries = 0
                cleanStreak++
                if (complete) overlays.setAnalyzed(a.capturedAt)
                // Video floutee en entier : l'IA ne voit pas le maillot sur chaque image (dos tourne, mouvement), le flou
                // reste tant que c'est la meme video (voir STICKY_CONFIRM_MS).
                val s = sticky
                if (s != null && keepSticky(a, s)) {
                    stickyClean++
                    val item = BlurItem(s.rect, a.mediaBlur ?: s.bitmap, s.prints)
                    sticky = item
                    showBlurs(listOf(item), a.target.pkg, a.target.windowId)
                    blursCapturedAt = a.capturedAt
                    overlays.hideShield()
                    if (diagOn()) Log.d(DIAG_TAG, "video gardee floutee ($stickyClean analyse(s) sans rien)")
                    return
                }
                if (s != null) Log.i(TAG, "Video plus floutee : $stickyClean analyses sans rien")
                // Video floutee sur une seule image jusqu'ici : le flou reste un moment (voir MEDIA_HOLD_MS).
                val m = a.media
                val held = pageBlurs().firstOrNull { !it.follows }
                if (s == null && m != null && held != null && held.rect == m && mediaHitRect == m &&
                    SystemClock.uptimeMillis() - mediaHitAt < MEDIA_HOLD_MS
                ) {
                    showBlurs(listOf(BlurItem(m, a.mediaBlur ?: held.bitmap, held.prints)), a.target.pkg, a.target.windowId)
                    blursCapturedAt = a.capturedAt
                    overlays.hideShield()
                    return
                }
                if (carried.isNotEmpty()) {
                    releaseSticky()
                    showBlurs(carried, a.target.pkg, a.target.windowId)
                } else if (!pageStill) {
                    dropBlurs()
                }
                overlays.hideShield()
                lastPositiveRect = null
                lastPositiveSig = null
                return
            }
            cleanStreak = 0
            val now = System.currentTimeMillis()
            Store.lastDetection = a.reason
            Store.lastDetectionAt = now
            // Meme zone detectee a l'analyse precedente (moins de 2,5 s, meme fenetre) ?
            val prevRect = lastPositiveRect
            val prevSig = lastPositiveSig
            val sameSpotAgain = prevRect != null && a.firstRect != null && now - lastPositiveAt < 2500 &&
                lastPositiveWindowId == a.target.windowId && iou(prevRect, a.firstRect) > 0.3f
            // Video : la zone detectee change alors que rien n'a defile.
            val movingContent = !a.scrolled && sameSpotAgain && prevSig != null && a.regionSig != null &&
                diff(prevSig, a.regionSig) > 12f
            val videoContext = a.videoHit || movingContent || a.target.pkg in SHORT_VIDEO_APPS
            lastPositiveRect = a.firstRect
            lastPositiveSig = a.regionSig
            lastPositiveAt = now
            lastPositiveWindowId = a.target.windowId
            // Dans une video (TikTok, Reels...), l'ecran noir + retour a l'accueil n'arrive que pour une nudite
            // grave et sure, vue 2 fois de suite au meme endroit. Le reste (maillot, doute) est seulement floute :
            // une image mal lue ne te sort jamais de l'appli.
            if (videoContext && a.severe && sameSpotAgain) {
                blockAndGoHome(OverlayManager.Kind.VIDEO)
                return
            }
            val fresh = countNewBlurs(a.items, a.printWidth)
            Log.i(TAG, "Flou : ${a.items.size} zone(s) dont $fresh nouvelle(s) dans ${a.target.pkg} (${a.reason}${if (videoContext) ", video" else ""})")
            if (pageStill) {
                addBlurs(a.items)
            } else {
                // (Video gardee floutee et detection ailleurs sur l'ecran seulement : la video reste floutee aussi.)
                val s = sticky
                val keep = s != null && a.items.none { it.rect == s.rect } && keepSticky(a, s)
                val kept = if (keep) listOf(BlurItem(s!!.rect, a.mediaBlur ?: s.bitmap, s.prints)) else emptyList()
                showBlurs(a.items + kept + carried, a.target.pkg, a.target.windowId)
                blursCapturedAt = a.capturedAt
            }
            trackSticky(a)
            overlays.hideShield()
            if (CURTAIN_ON && a.items.any { it.follows }) {
                curtainUntil = SystemClock.uptimeMillis() + CURTAIN_MS
                overlays.armCurtain(curtainUntil, a.target.bounds)
            }
            if (complete) overlays.setAnalyzed(a.capturedAt)
            if (videoContext) {
                // Flou tout de suite, et nouvelle analyse au plus vite pour confirmer : une nudite grave pas encore vue
                // deux fois (ecran noir), ou une video plein ecran pas encore gardee floutee. Ailleurs (grille de
                // vignettes deja floutees), le rythme normal suffit : avant, une grille de TikTok etait reanalysee sans
                // arret, trois fois par seconde, tant qu'elle restait a l'ecran.
                val mediaHit = a.media != null && a.items.any { it.rect == a.media }
                if ((a.severe && !sameSpotAgain) || (mediaHit && sticky == null)) {
                    rerunRequested = true
                    rerunFast = true
                }
                return
            }
            // Pause + accueil seulement pour de nouvelles images (on fait defiler pour en voir d'autres).
            if (fresh > 0 && registerPositive(a.target.pkg)) blockAndGoHome(OverlayManager.Kind.REPEAT)
        } finally {
            rerunIfRequested()
        }
    }

    /**
     * Flous deja affiches a garder avec ceux de cette analyse, quand elle n'a pas vu la page comme il faut (capture
     * en plein defilement, vignettes pas decrites) : ceux qui suivent leur image, sont encore a l'ecran, et que
     * l'analyse n'a pas retrouves (a la place ou le defilement les a menes).
     */
    private fun carriedBlurs(a: Analysis): List<BlurItem> {
        if (a.target.windowId != shownWindowId) return emptyList()
        // Video plein ecran floutee par cette analyse : elle couvre deja tout.
        if (a.media != null && a.items.any { it.rect == a.media }) return emptyList()
        val now = SystemClock.uptimeMillis()
        val fresh = a.items.map { placeNow(it) }
        return pageBlurs().mapNotNull { old ->
            // (Duree comptee depuis que le flou est garde, pas depuis sa capture : sur une page restee longtemps
            // immobile, tous les flous etaient "trop vieux" et tombaient au premier defilement.)
            if (!old.follows || (old.carriedAt != 0L && now - old.carriedAt > CARRY_MS)) return@mapNotNull null
            val r = placeNow(old)
            // Encore assez visible (pas reduit a une bande au bord de la liste), dans la fenetre analysee...
            if (r.width() < old.rect.width() / 3 || r.height() < old.rect.height() / 3 || !Rect.intersects(r, a.target.bounds)) return@mapNotNull null
            // ... et pas deja couvert par un flou de cette analyse. (Couvert pour de bon : en plein defilement,
            // l'analyse ne pose souvent qu'un petit flou autour de ce qu'elle a vu, la ou l'ancien couvrait la vignette.)
            if (fresh.any { f -> coveredShare(r, f) > 0.7f }) return@mapNotNull null
            if (old.carriedAt != 0L) old else BlurItem(old.rect, old.bitmap, old.prints, old.at, follows = true, carriedAt = now)
        }
    }

    /** Part de `r` couverte par `by`. */
    private fun coveredShare(r: Rect, by: Rect): Float {
        val i = Rect()
        if (!i.setIntersect(r, by)) return 0f
        val area = r.width().toLong() * r.height()
        return if (area <= 0L) 0f else i.width().toFloat() * i.height() / area
    }

    /**
     * Detection dans la video plein ecran : deux images floutees sur la meme video en STICKY_CONFIRM_MS, et elle reste
     * floutee en entier jusqu'au changement de video. Une capture faite pendant un defilement ne compte pas (elle
     * montre peut-etre encore la video d'avant).
     */
    private fun trackSticky(a: Analysis) {
        val m = a.media ?: return
        val item = a.items.firstOrNull { it.rect == m } ?: return
        val now = SystemClock.uptimeMillis()
        val s = sticky
        if (s != null && stickyWindowId == a.target.windowId && s.rect == m) {
            sticky = item
            stickyLastHitAt = now
            stickyClean = 0
            return
        }
        if (a.capturedAt - lastScrollAt < SETTLE_MS) return
        val prev = mediaHitRect
        if (prev == m && now - mediaHitAt <= STICKY_CONFIRM_MS) {
            sticky = item
            stickyWindowId = a.target.windowId
            stickyLastHitAt = now
            stickyClean = 0
            Log.i(TAG, "Video floutee en entier jusqu'a la suivante (${a.target.pkg})")
        }
        mediaHitRect = Rect(m)
        mediaHitAt = now
    }

    /** La video floutee en entier est toujours a l'ecran, et pas encore assez longtemps sans rien pour la deflouter. */
    private fun keepSticky(a: Analysis, s: BlurItem): Boolean {
        if (a.target.windowId != stickyWindowId || a.media != s.rect) return false
        val quietFor = SystemClock.uptimeMillis() - stickyLastHitAt
        return stickyClean + 1 < STICKY_CLEAN_RUNS || quietFor < STICKY_HOLD_MS
    }

    private fun onSecureWindow(t: Target) {
        if (t.pkg in BROWSERS) {
            // Fenetre protegee contre la capture dans un navigateur = navigation privee.
            if (!overlays.isBlockShown()) blockAndGoHome(OverlayManager.Kind.PRIVATE)
        } else {
            // Appli qui interdit les captures (photo ephemere, banque...) : on ne voit rien, on ne masque rien.
            clearScreenOverlays("fenetre protegee contre la capture")
        }
    }

    private fun collectImageNodes(w: AccessibilityWindowInfo, maxMs: Long): Walk {
        val started = SystemClock.uptimeMillis()
        val root = try {
            w.root
        } catch (_: Throwable) {
            null
        } ?: return Walk(emptyList(), cut = false, swimwear = false, ms = SystemClock.uptimeMillis() - started)
        val out = ArrayList<NodeBox>()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        var swimwear = false
        // Limite de temps en plus de la limite de nombre : chaque question posee a une appli figee attend 5 s, et
        // 350 elements bloqueraient l'analyse pendant des minutes (plus rien ne serait floute, meme ailleurs).
        val deadline = started + maxMs
        while (queue.isNotEmpty() && visited < 350 && SystemClock.uptimeMillis() < deadline) {
            val n = queue.removeFirst()
            visited++
            try {
                val cls = n.className?.toString().orEmpty()
                val id = n.viewIdResourceName.orEmpty()
                val video = cls.contains("VideoView") || cls.contains("TextureView") || cls.contains("SurfaceView") ||
                    id.contains("video", ignoreCase = true) || id.contains("player", ignoreCase = true)
                val image = cls.contains("Image")
                if ((image || video) && n.isVisibleToUser) {
                    val r = Rect()
                    n.getBoundsInScreen(r)
                    if (r.width() >= 120 && r.height() >= 120) out += NodeBox(r, video, cls.substringAfterLast('.'), id.substringAfterLast('/'))
                }
                // La page parle-t-elle de maillots de bain ? Seulement une recherche tapee (champ de recherche, barre
                // d'adresse) ou un mot-diese (#bikini) : un texte quelconque ne prouve rien, la liste des recherches
                // passees de TikTok affiche "maillot de bain" pendant qu'on tape "sam sulek". (Le texte n'est ni garde
                // ni ecrit dans le journal.)
                if (!swimwear) {
                    val text = n.text
                    if (text != null && text.length >= 5 && n.isVisibleToUser) {
                        swimwear = SwimwearWords.hasTag(text) || ((n.isEditable || isSearchField(n)) && SwimwearWords.matches(text))
                    }
                }
                for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
            } catch (_: Throwable) {
            }
        }
        return Walk(out, cut = queue.isNotEmpty() && visited < 350, swimwear = swimwear, ms = SystemClock.uptimeMillis() - started)
    }

    /**
     * Zones a flouter quand l'appli n'a pas ete interrogee (page en mouvement) : chaque detection prend la largeur
     * de sa colonne dans la derniere grille vue et la hauteur d'une vignette. Sans grille connue, la detection un peu
     * agrandie. (Avant : detections agrandies puis fusionnees, soit un grand flou a cheval sur plusieurs vignettes.)
     */
    private fun cellBoxes(hits: List<Detection>, win: Box, t: Target): List<Box> {
        val cells = if (!t.side && gridWindowId == t.windowId && SystemClock.uptimeMillis() - gridAt < 3 * GRID_MEMORY_MS) gridCells else emptyList()
        val h = cells.maxOfOrNull { it.height } ?: 0
        val out = ArrayList<Box>()
        for (d in hits) {
            val cx = d.cx.toInt()
            val cy = d.cy.toInt()
            val col = cells.firstOrNull { cx >= it.left && cx < it.right }
            val cell = if (col != null && h > 0) Box(col.left, cy - h * 55 / 100, col.right, cy + h * 55 / 100).intersect(win) else null
            val box = cell ?: Box.of(d).expand(0.3f, win)
            // Deux detections sur la meme vignette (haut et bas du maillot) : un seul flou. Deux vignettes l'une
            // au-dessus de l'autre : chacune le sien.
            val i = out.indexOfFirst { it.iou(box) > 0.3f }
            if (i >= 0) out[i] = out[i].union(box) else out += box
        }
        return out
    }

    /**
     * La video ou la photo plein ecran de la page (fil d'analyse) : la plus grande image de l'ecran, si elle couvre
     * au moins MEDIA_SHARE de la fenetre. Une detection dedans floute toute cette zone.
     *
     * Une grille de vignettes n'en est pas une : dans les resultats de recherche de TikTok, le fond de la liste est
     * une image de la taille de la page, et pendant un defilement les vignettes disparaissent un instant de ce que
     * l'appli decrit. Jusqu'a la 1.4, chaque defilement de la grille floutait donc l'ecran entier.
     */
    private fun mediaOf(t: Target, win: Box, nodes: List<ScreenNode>, scrolled: Boolean): Box? {
        val now = SystemClock.uptimeMillis()
        var big: ScreenNode? = null
        val thumbs = ArrayList<Box>()
        for (n in nodes) {
            val b = n.box.intersect(win) ?: continue
            if (b.area >= win.area * MEDIA_SHARE) {
                // (A taille egale, le lecteur video l'emporte sur une image.)
                val cur = big
                if (cur == null || b.area > cur.box.area || (b.area == cur.box.area && n.video && !cur.video)) big = ScreenNode(b, n.video)
            } else if (b.area >= win.area * 0.04f && b.width < win.width * 0.7f && thumbs.none { it.iou(b) > 0.85f }) {
                thumbs += b
            }
        }
        val gridNow = thumbs.size >= 2
        gridSeen = gridNow
        if (gridNow && !t.side) {
            gridWindowId = t.windowId
            gridBox = big?.box
            gridAt = now
            gridCells = thumbs.toList()
        }
        val gridRecently = !t.side && gridWindowId == t.windowId && now - gridAt < GRID_MEMORY_MS
        if (big != null) {
            // Lecteur video (TikTok, Reels, Shorts) : c'est la video de la page.
            if (big.video) return big.box
            // Grande image : une photo ouverte, sauf si c'est le fond d'une grille ou une page en plein defilement.
            if (gridNow || scrolled) return null
            val known = gridBox
            if (gridRecently && (known == null || known.iou(big.box) > 0.9f)) return null
            return big.box
        }
        // TikTok sans aucune grande image connue : toute la fenetre, sauf dans une grille.
        return if (t.pkg in FULLSCREEN_FEEDS && !t.side && !gridNow && !gridRecently && !scrolled) win else null
    }

    /**
     * Diagnostic : garde la capture analysee (JPEG) et tout ce que l'analyse en a tire (images de l'ecran, detections
     * brutes de chaque zone, flous), pour la rejouer a l'identique sur le PC. Ecrit sur un fil a part.
     */
    private fun saveDiag(
        bmp: Bitmap, t: Target, origin: Rect, win: Box, nodeBoxes: List<NodeBox>, nodes: List<ScreenNode>,
        raw: Map<Box, List<Detection>>, result: com.focus.core.ScreenResult, boxes: List<Box>, media: Box?, ms: Long, swimwear: Boolean,
    ) {
        // (Plafond par session : un diagnostic oublie ne tourne pas indefiniment ; le journal, lui, continue.)
        if (diagCount >= DIAG_SESSION_MAX) return
        val dir = getExternalFilesDir("diag") ?: return
        val copy = try {
            bmp.copy(Bitmap.Config.ARGB_8888, false)
        } catch (_: Throwable) {
            null
        } ?: return
        val h = diagHandler ?: HandlerThread("focus-diag").let { th ->
            th.start()
            diagThread = th
            Handler(th.looper).also { diagHandler = it }
        }
        fun b(x: Box) = "${x.left},${x.top},${x.right},${x.bottom}"
        fun d(x: Detection) = "%d:%.3f:%.0f:%.0f:%.0f:%.0f".format(java.util.Locale.ROOT, x.cls, x.score, x.x1, x.y1, x.x2, x.y2)
        val text = buildString {
            append("pkg=").append(t.pkg).append('\n')
            append("window=${t.bounds.left},${t.bounds.top},${t.bounds.right},${t.bounds.bottom}\n")
            append("origin=${origin.left},${origin.top},${origin.right},${origin.bottom}\n")
            append("size=${bmp.width},${bmp.height}\n")
            append("win=").append(b(win)).append('\n')
            nodeBoxes.zip(nodes).forEach { (nb, n) -> append("node=${b(n.box)},${if (n.video) 1 else 0},${nb.cls},${nb.id}\n") }
            raw.forEach { (r, ds) -> append("region=").append(b(r)).append('|').append(ds.filter { it.score >= 0.2f }.joinToString(";") { d(it) }).append('\n') }
            result.hits.forEach { append("hit=").append(d(it)).append('\n') }
            boxes.forEach { append("blur=").append(b(it)).append('\n') }
            media?.let { append("media=").append(b(it)).append('\n') }
            append("reason=").append(result.reason ?: "").append('\n')
            append("swimwear=").append(if (swimwear) 1 else 0).append('\n')
            append("ms=").append(ms).append('\n')
        }
        val name = "${System.currentTimeMillis()}_${++diagCount}"
        h.post {
            try {
                java.io.File(dir, "$name.jpg").outputStream().use { copy.compress(Bitmap.CompressFormat.JPEG, 95, it) }
                java.io.File(dir, "$name.txt").writeText(text)
                val files = dir.listFiles()?.filter { it.name.endsWith(".jpg") }?.sortedBy { it.name }.orEmpty()
                files.take(maxOf(0, files.size - DIAG_MAX_FILES)).forEach { f ->
                    f.delete()
                    java.io.File(dir, f.name.removeSuffix(".jpg") + ".txt").delete()
                }
            } catch (e: Throwable) {
                Log.w(DIAG_TAG, "capture du diagnostic", e)
            } finally {
                copy.recycle()
            }
        }
    }

    /** Efface les captures du diagnostic (fil d'analyse). */
    private fun wipeDiag() {
        try {
            val dir = java.io.File(getExternalFilesDir(null), "diag")
            if (dir.isDirectory) dir.deleteRecursively()
        } catch (t: Throwable) {
            Log.w(TAG, "effacement du diagnostic", t)
        }
    }

    /**
     * Meme ecran : presque aucune difference en moyenne ET aucun point qui change vraiment
     * (une nouvelle photo qui s'affiche ne change qu'une partie de l'ecran, mais nettement ;
     * meme sombre sur fond sombre, elle fait bouger plusieurs des 720 points).
     */
    private fun sameScreen(a: IntArray, b: IntArray): Boolean {
        if (a.size != b.size) return false
        var sum = 0L
        var max = 0
        for (i in a.indices) {
            val d = abs(a[i] - b[i])
            sum += d
            if (d > max) max = d
        }
        return max <= 12 && sum.toFloat() / a.size < 2f
    }

    /** Part des points de l'ecran qui ont nettement change (0 a 1). */
    private fun changedShare(a: IntArray, b: IntArray): Float {
        if (a.size != b.size || a.isEmpty()) return 1f
        var n = 0
        for (i in a.indices) if (abs(a[i] - b[i]) > 24) n++
        return n.toFloat() / a.size
    }

    private fun diff(a: IntArray, b: IntArray): Float {
        if (a.size != b.size) return 255f
        var s = 0L
        for (i in a.indices) s += abs(a[i] - b[i])
        return s.toFloat() / a.size
    }

    /**
     * Version reduite et floutee d'une zone : agrandie a l'ecran, c'est le flou. Le flou est calcule ici, une fois,
     * sur la petite image (voir SoftBlur) : le calque n'a plus rien a calculer quand il s'affiche ou se deplace.
     */
    private fun shrink(src: Bitmap, r: Rect, factor: Int, smooth: Int): Bitmap {
        // Par paliers de 4 au plus : un seul grand saut sauterait des pixels, et la couleur du flou
        // changerait d'une analyse a l'autre (scintillement pendant le defilement).
        var div = minOf(4, factor).coerceAtLeast(1)
        var cur = Bitmap.createBitmap(max(2, r.width() / div), max(2, r.height() / div), Bitmap.Config.ARGB_8888)
        Canvas(cur).drawBitmap(src, r, Rect(0, 0, cur.width, cur.height), filterPaint)
        while (div < factor) {
            div = minOf(div * 4, factor)
            val out = Bitmap.createBitmap(max(2, r.width() / div), max(2, r.height() / div), Bitmap.Config.ARGB_8888)
            Canvas(out).drawBitmap(cur, null, Rect(0, 0, out.width, out.height), filterPaint)
            cur.recycle()
            cur = out
        }
        val w = cur.width
        val h = cur.height
        val px = IntArray(w * h)
        cur.getPixels(px, 0, w, 0, 0, w, h)
        SoftBlur.blur(px, w, h, smooth)
        cur.setPixels(px, 0, w, 0, 0, w, h)
        return cur
    }

    /** `r` est aux trois cinquiemes au moins dans `zone`. */
    private fun mostlyInside(r: Rect, zone: Rect): Boolean {
        val i = Rect()
        if (!i.setIntersect(r, zone)) return false
        return i.width().toLong() * i.height() * 5 >= r.width().toLong() * r.height() * 3
    }

    private fun iou(a: Rect, b: Rect): Float {
        val i = Rect()
        if (!i.setIntersect(a, b)) return 0f
        val inter = i.width().toFloat() * i.height()
        val union = a.width().toFloat() * a.height() + b.width().toFloat() * b.height() - inter
        return if (union <= 0f) 0f else inter / union
    }

    /**
     * Compte les images floutees nouvelles (pas deja vues depuis 1 min) et renvoie leur nombre. Une meme image
     * n'est comptee qu'une fois, qu'elle soit refloutee au meme endroit (menu ferme, ecran rallume) ou qu'elle
     * ait defile : faire descendre lentement une seule photo ne declenche pas la pause.
     */
    private fun countNewBlurs(items: List<BlurItem>, printWidth: Int): Int {
        val now = System.currentTimeMillis()
        val scrolled = scrolledSinceLastPositive
        scrolledSinceLastPositive = false
        var added = 0
        for (item in items) {
            val r = item.rect
            if (seen.isNew(Box(r.left, r.top, r.right, r.bottom), item.prints, now, printWidth, scrolled)) {
                Store.addBlock(BlockKind.IMAGE)
                added++
            }
        }
        return added
    }

    /** Vrai a la 3e detection en 1 minute dans la meme appli. */
    private fun registerPositive(pkg: String): Boolean {
        val now = System.currentTimeMillis()
        val last = positiveLog.lastOrNull { it.first == pkg }
        // (2 s et non plus 4 : en faisant defiler, trois images floutees en 4 s ne comptaient que pour une.)
        if (last != null && now - last.second < 2000) return false
        positiveLog.addLast(pkg to now)
        while (positiveLog.isNotEmpty() && now - positiveLog.first().second > 60_000) positiveLog.removeFirst()
        if (positiveLog.count { it.first == pkg } >= 3) {
            positiveLog.removeAll { it.first == pkg }
            return true
        }
        return false
    }

    // --- Navigateurs et recherches ---

    private fun checkBrowserUrl(pkg: String, throttled: Boolean) {
        val now = SystemClock.uptimeMillis()
        if (throttled && now - lastUrlCheckAt < 700) return
        lastUrlCheckAt = now
        if (overlays.isBlockShown()) return
        val root = rootInActiveWindow ?: return
        if (root.packageName?.toString() != pkg) return
        val bar = findUrlBar(root, pkg) ?: return
        val host = UrlText.hostOf(bar.text)
        val siteBlocked = host != null && (Filters.domains.isBlocked(host) || BlockLog.recentlyBlocked(host))
        val keyword = when {
            siteBlocked -> null
            // Adresse complete : seuls le nom du site, le chemin lisible et les termes de recherche comptent.
            host != null -> KeywordFilter.matchUrl(bar.text)
            else -> KeywordFilter.match(bar.text)
        }
        if (!siteBlocked && keyword == null) {
            typingText = null
            return
        }
        if (keyword != null && host == null && bar.focused && KeywordFilter.matchIsOnLastWord(bar.text) && keyboardShown()) {
            // Recherche en cours de saisie dans la barre (Chrome ne previent pas a chaque lettre, on lit la barre) et
            // le mot detecte est le dernier : il est peut-etre inacheve ("anal" avant "analyse", "sex" avant
            // "sexologue"). On ne bloque que si le texte n'a plus bouge pendant 2 s.
            val needed = TYPING_PAUSE_MS + TYPING_GRACE_MS
            if (bar.text != typingText) {
                typingText = bar.text
                typingSince = now
            }
            val waited = now - typingSince
            if (waited < needed) {
                scheduleUrlRecheck(pkg, needed - waited + 50)
                return
            }
        }
        typingText = null
        if (keyword != null) Store.addBlock(BlockKind.SEARCH)
        showBlock(if (siteBlocked) OverlayManager.Kind.SITE else OverlayManager.Kind.SEARCH)
        performGlobalAction(GLOBAL_ACTION_BACK)
    }

    private fun findUrlBar(root: AccessibilityNodeInfo, pkg: String): UrlBar? {
        for (id in URL_BAR_IDS[pkg].orEmpty()) {
            val n = try {
                root.findAccessibilityNodeInfosByViewId(id)?.firstOrNull()
            } catch (_: Throwable) {
                null
            } ?: continue
            urlIdsSeen += pkg
            val t = n.text?.toString()
            if (!t.isNullOrBlank()) return UrlBar(t, n.isFocused)
        }
        // Les identifiants connus marchent pour ce navigateur : si la barre est introuvable, c'est qu'elle est
        // masquee (page defilee). Inutile de fouiller la page web, on y prendrait un champ de formulaire.
        if (pkg in urlIdsSeen) return null
        // Repli (identifiants inconnus) : premier champ de saisie en haut de l'ecran.
        val limit = resources.displayMetrics.heightPixels * 0.3f
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < 150) {
            val n = queue.removeFirst()
            visited++
            try {
                if (n.isEditable) {
                    val r = Rect()
                    n.getBoundsInScreen(r)
                    if (r.top < limit) return n.text?.toString()?.takeIf { it.isNotBlank() }?.let { UrlBar(it, n.isFocused) }
                }
                for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
            } catch (_: Throwable) {
            }
        }
        return null
    }

    /** Relit la barre d'adresse un peu plus tard (le texte en cours de saisie a-t-il bouge ?). */
    private fun scheduleUrlRecheck(pkg: String, delayMs: Long) {
        urlRecheck?.let { ctl.removeCallbacks(it) }
        val r = Runnable { safely { checkBrowserUrl(pkg, throttled = false) } }
        urlRecheck = r
        ctl.postDelayed(r, delayMs)
    }

    private fun keyboardShown(): Boolean = try {
        windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
    } catch (_: Throwable) {
        false
    }

    private fun isUrlBar(n: AccessibilityNodeInfo, pkg: String): Boolean {
        val id = n.viewIdResourceName ?: return false
        return URL_BAR_IDS[pkg]?.contains(id) == true
    }

    private fun scheduleTextCheck(pkg: String, src: AccessibilityNodeInfo?, snapshot: String?) {
        if (pkg in MESSAGING) return
        if (src != null) {
            if (!src.isEditable || src.isPassword) return
            if (pkg !in BROWSERS && !isSearchField(src)) return
        } else if (pkg !in BROWSERS) {
            return
        }
        // (Le texte tape n'est jamais ecrit dans le journal, seulement sa longueur.)
        Log.v(TAG, "Texte tape dans $pkg (${snapshot?.length ?: 0} car., champ ${if (src != null) "connu" else "inconnu"})")
        pendingTextCheck?.let { ctl.removeCallbacks(it) }
        // On attend que la frappe s'arrete (evite de bloquer "sex" en tapant "sexualite").
        val r = Runnable { safely { checkTypedText(pkg, src, snapshot, firstPass = true) } }
        pendingTextCheck = r
        ctl.postDelayed(r, TYPING_PAUSE_MS)
    }

    private fun isSearchField(n: AccessibilityNodeInfo): Boolean {
        val id = n.viewIdResourceName?.lowercase().orEmpty()
        val hint = n.hintText?.toString()?.lowercase().orEmpty()
        val cls = n.className?.toString().orEmpty()
        val keys = listOf("search", "query", "url", "omnibox", "recherch")
        return keys.any { id.contains(it) || hint.contains(it) } || cls.contains("SearchView") || cls.contains("AutoCompleteTextView")
    }

    private fun checkTypedText(pkg: String, node: AccessibilityNodeInfo?, fallback: String?, firstPass: Boolean) {
        if (!Store.protectionEnabled) return
        val text = node?.let {
            try {
                it.refresh()
                it.text?.toString()
            } catch (_: Throwable) {
                null
            }
        } ?: fallback ?: return
        // Dans une page web, un long texte (message, commentaire, formulaire) n'est pas une recherche :
        // on ne l'efface pas parce qu'un mot de la liste s'y trouve.
        if (pkg in BROWSERS && node != null && !isUrlBar(node, pkg) && !isSearchField(node) &&
            (text.length > MAX_QUERY_CHARS || text.contains('\n'))
        ) return
        val host = UrlText.hostOf(text)
        val blockedHost = host != null && Filters.domains.isBlocked(host)
        val keyword = when {
            blockedHost -> null
            host != null -> KeywordFilter.matchUrl(text)
            else -> KeywordFilter.match(text)
        }
        if (!blockedHost && keyword == null) return
        if (firstPass && host == null && node != null && node.isFocused && KeywordFilter.matchIsOnLastWord(text)) {
            // Le mot detecte est le dernier, et le champ est encore actif : il est peut-etre inacheve
            // ("anal" avant "analyse"). On reverifie un peu plus tard avant de bloquer.
            val r = Runnable { safely { checkTypedText(pkg, node, fallback, firstPass = false) } }
            pendingTextCheck = r
            ctl.postDelayed(r, TYPING_GRACE_MS)
            return
        }
        node?.let { n ->
            try {
                val args = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "")
                }
                n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            } catch (_: Throwable) {
            }
        }
        Store.addBlock(BlockKind.SEARCH)
        if (!overlays.isBlockShown()) showBlock(if (blockedHost) OverlayManager.Kind.SITE else OverlayManager.Kind.SEARCH)
    }

    // --- Applis bloquees ---

    private fun checkBlockedApp(pkg: String): Boolean {
        if (pkg !in Store.blockedApps && pkg !in Lockdown.bypassCache) return false
        blockAndGoHome(OverlayManager.Kind.APP)
        return true
    }

    // --- Pages de blocage ---

    private fun showBlock(kind: OverlayManager.Kind) {
        // Ecran eteint entre-temps : la page se poserait sur l'ecran de verrouillage ou sur un appel entrant.
        if (!screenOn) return
        overlays.showBlock(
            kind, Messages.pick(), Store.currentDays(),
            onHome = { performGlobalAction(GLOBAL_ACTION_HOME) },
            onSos = { openSos() },
        )
    }

    /** Verrou moyen : explique pourquoi la page vient de se refermer, et comment desactiver Focus pour de bon. */
    private fun showLocked() {
        if (!screenOn || overlays.isBlockShown()) return
        sideBlurs.clear()
        dropBlurs()
        overlays.clearBlurs()
        overlays.hideShield()
        overlays.showBlock(
            OverlayManager.Kind.LOCKED,
            "Pour désactiver Focus : ouvre Focus → Réglages → Désactiver la protection. Il faut attendre 24 h, puis confirmer.",
            Store.currentDays(),
            onHome = { performGlobalAction(GLOBAL_ACTION_HOME) },
            onSos = { openSos() },
        )
    }

    private fun blockAndGoHome(kind: OverlayManager.Kind) {
        Log.i(TAG, "Blocage + accueil : $kind")
        pageEpoch++
        sideBlurs.clear()
        dropBlurs()
        overlays.clearBlurs()
        overlays.hideShield()
        // Le bouclier ne doit pas revenir par-dessus la page de blocage avec l'image de l'appli qu'on quitte.
        overlays.forgetFrame()
        lastSignature = null
        if (kind == OverlayManager.Kind.VIDEO || kind == OverlayManager.Kind.REPEAT) Store.addBlock(BlockKind.IMAGE)
        showBlock(kind)
        performGlobalAction(GLOBAL_ACTION_HOME)
    }

    private fun openSos() {
        try {
            startActivity(
                Intent(this, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    .putExtra(MainActivity.EXTRA_SOS, true),
            )
        } catch (t: Throwable) {
            Log.w(TAG, "SOS", t)
        }
    }
}
