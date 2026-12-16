package com.focus.guard.screen

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.TransitionDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.TypedValue
import android.view.Choreographer
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.focus.core.Box
import com.focus.core.HitPrint
import com.focus.core.ScrollTrack
import com.focus.guard.data.Messages
import kotlin.math.abs

/**
 * Une zone a flouter : position a l'ecran + version reduite et deja floutee de l'image.
 * `prints` : empreintes des zones detectees dedans, pour reconnaitre la meme image apres un defilement.
 * `at` : moment de la capture d'ou vient ce flou (uptimeMillis). `follows` : le flou suit le defilement de la
 * page depuis ce moment (vignette d'une grille, photo d'un fil) ; faux pour une video plein ecran, qui reste
 * couverte tant qu'une nouvelle analyse n'a pas dit ce qu'il y a dessous.
 */
class BlurItem(
    val rect: Rect,
    val bitmap: Bitmap,
    val prints: List<HitPrint> = emptyList(),
    val at: Long = 0L,
    val follows: Boolean = false,
    /** Flou garde pendant un defilement alors que l'analyse ne l'a pas retrouve : depuis quand (0 : jamais). */
    val carriedAt: Long = 0L,
)

/**
 * Force du flou. SHRINK : l'image est reduite d'autant, puis SMOOTH : floutee a cette petite taille (demi-largeur
 * de la moyenne, en points de la petite image ; voir SoftBlur). VEIL : voile sombre pose dessus, de 0 (aucun) a
 * 255 (noir).
 *
 * (Jusqu'a la 1.4 : reduction par 48, puis flou de 24 dp recalcule par la carte graphique a chaque image affichee.
 * Meme force a l'oeil, un peu plus, sans ce calcul.)
 */
internal object BlurStrength {
    const val IMAGE_SHRINK = 12
    const val IMAGE_SMOOTH = 4
    const val IMAGE_VEIL = 165

    /** Video plein ecran : flou deux fois plus fort (sur tout l'ecran, une silhouette se devinait encore). */
    const val MEDIA_SHRINK = 24
    const val MEDIA_SMOOTH = 5

    const val SHIELD_SHRINK = 10
    const val SHIELD_SMOOTH = 5
    const val SHIELD_VEIL = 170
}

/**
 * Calques poses par-dessus les autres applis (fenetres d'accessibilite, sans permission en plus) :
 * flous sur les images, "bouclier" plein ecran pendant un changement de page, page de blocage.
 * Utilisable depuis n'importe quel fil : les vues sont toujours manipulees sur le fil principal.
 *
 * Tous les flous sont dans UNE fenetre transparente qui couvre l'ecran (jusqu'a la 1.4 : une fenetre par flou).
 * Deplacer un flou n'est plus qu'un changement de position dans cette fenetre, fait a chaque image affichee
 * pendant un defilement (voir ScrollTrack) : avant, chaque deplacement etait une demande au systeme, par flou.
 */
class OverlayManager(private val ctx: Context, private val track: ScrollTrack) {

    enum class Kind(val title: String) {
        SITE("Site bloqué"),
        SEARCH("Recherche bloquée"),
        VIDEO("Contenu bloqué"),
        REPEAT("On fait une pause"),
        PRIVATE("Navigation privée bloquée"),
        APP("Application bloquée"),
        LOCKED("Focus est verrouillé"),
    }

    private companion object {
        const val TAG = "FocusOverlay"
        val ACCENT = Color.parseColor("#3FBF7F")
        val BG = Color.parseColor("#FF0F1214")

        /** Sans nouveau mouvement de la page, le bouclier ne reste jamais plus longtemps que ca. */
        const val SHIELD_MAX_MS = 900L

        /** Et jamais plus longtemps que ca d'affilee, meme si la page n'arrete pas de bouger. */
        const val SHIELD_RUN_MS = 6000L

        /** Apres un bouclier alle au bout, repos avant le suivant (double a chaque fois, 1 minute au plus). */
        const val SHIELD_REST_MS = 4000L

        /** Duree d'une image affichee, au pire (60 images par seconde). */
        const val FRAME_MS = 17L

        /** Un flou apparait et disparait en fondu, et son image change en fondu : plus d'a-coups a chaque analyse. */
        const val FADE_IN_MS = 140L
        const val FADE_OUT_MS = 180L
        const val CROSS_MS = 220

        /** Le rideau ne reste jamais plus longtemps que ca apres le dernier pas de defilement. */
        const val CURTAIN_MAX_MS = 2500L
        val CURTAIN = Color.parseColor("#F514181B")
    }

    // Le bouclier couvre toute la fenetre le temps qu'une nouvelle page soit analysee. Sur un contenu qui change
    // tout seul a cote d'une image floutee, il restait pose en permanence : fenetre figee sous une image floue.
    // Il a donc une duree maximale, puis des temps de repos de plus en plus longs.
    private var shieldRuns = 0
    private var shieldRestUntil = 0L

    private val autoHideShield: Runnable = Runnable {
        // La page s'est arretee de bouger : fin normale.
        shieldRuns = 0
        removeShield()
    }
    private val endShieldRun: Runnable = Runnable {
        shieldRuns = minOf(shieldRuns + 1, 5)
        shieldRestUntil = SystemClock.uptimeMillis() + minOf(SHIELD_REST_MS shl (shieldRuns - 1), 60_000L)
        removeShield()
    }

    private val wm = ctx.getSystemService(WindowManager::class.java)
    private val main = Handler(Looper.getMainLooper())

    /** Fenetre transparente qui porte tous les flous ; n'existe que tant qu'il y en a. */
    private var layer: FrameLayout? = null
    private val layerOrigin = IntArray(2)
    private val blurViews = ArrayList<FrameLayout>()
    private val clip = Rect()
    private val target = Rect()
    private var ticking = false
    /** Flous en train de disparaitre en fondu (encore dans la fenetre, plus dans `blurViews`). */
    private var leaving = 0
    /** Change quand la fenetre des flous est retiree : un fondu qui se termine apres ne touche plus a rien. */
    private var layerGen = 0

    // Rideau : pendant qu'une page qui a des images floutees defile, la bande qui vient d'entrer a l'ecran n'a pas
    // encore ete analysee. Elle est couverte d'un voile sombre jusqu'a l'analyse suivante, au lieu de montrer une
    // seconde les images qui arrivent (ou, comme jusqu'a la 1.4, de flouter tout l'ecran).
    private var curtain: View? = null
    private var curtainEdge: View? = null
    @Volatile private var curtainUntil = 0L
    @Volatile private var analyzedAt = 0L
    @Volatile private var pageBounds: Rect? = null
    private val hideCurtainLater = Runnable { placeCurtain(SystemClock.uptimeMillis()) }
    /** Le rideau est en train de s'effacer en fondu. */
    private var curtainFading = false
    private var shield: ImageView? = null
    private var block: View? = null
    private var lastFrame: Bitmap? = null
    private var lastFrameBounds: Rect? = null

    // Copies lisibles depuis n'importe quel fil.
    @Volatile private var blurCount = 0
    @Volatile private var blockShown = false
    @Volatile private var shieldShown = false

    fun hasBlurs() = blurCount > 0
    fun isBlockShown() = blockShown

    private fun ui(block: () -> Unit) {
        if (Looper.myLooper() === Looper.getMainLooper()) block() else main.post(block)
    }

    // --- Flous ---

    fun setBlurs(items: List<BlurItem>): Unit = ui { applyBlurs(items) }

    private fun applyBlurs(items: List<BlurItem>) {
        val now = SystemClock.uptimeMillis()
        if (items.isEmpty() && blurViews.isEmpty()) {
            placeCurtain(now)
            return
        }
        val host = host() ?: return
        host.getLocationOnScreen(layerOrigin)
        // Chaque flou garde sa vue d'une analyse a l'autre : celle qui est deja posee sur la meme image. (Jusqu'a la
        // 1.5, les vues etaient reprises dans l'ordre : a chaque analyse, les flous echangeaient leurs places, leurs
        // images et leurs textes.) Un flou nouveau apparait en fondu, un flou qui n'a plus lieu d'etre s'efface.
        val free = ArrayList(blurViews)
        val next = ArrayList<FrameLayout>(items.size)
        for (item in items) {
            target.set(item.rect)
            if (item.follows) {
                val r = item.rect
                val s = track.moved(Box(r.left, r.top, r.right, r.bottom), item.at, now)
                target.offset(s.dx, s.dy)
            }
            var best: FrameLayout? = null
            var bestShare = 0.35f
            for (v in free) {
                val share = overlap(v, target)
                if (share > bestShare) {
                    best = v
                    bestShare = share
                }
            }
            val v = best ?: createBlurView().also { nv ->
                host.addView(nv, FrameLayout.LayoutParams(1, 1))
                nv.alpha = 0f
                nv.animate().alpha(1f).setDuration(FADE_IN_MS).start()
            }
            if (best != null) free.remove(best)
            bindBlur(v, item)
            place(v, item, now)
            next += v
        }
        for (v in free) leave(v)
        blurViews.clear()
        blurViews.addAll(next)
        blurCount = blurViews.size
        placeCurtain(now)
        // La page defile en ce moment : ces flous-ci la suivent aussi.
        if (track.active(now)) follow()
    }

    /** Part commune (intersection sur union) entre la place actuelle d'une vue et un rectangle de l'ecran. */
    private fun overlap(v: View, r: Rect): Float {
        val lp = v.layoutParams
        val left = v.translationX.toInt() + layerOrigin[0]
        val top = v.translationY.toInt() + layerOrigin[1]
        val iw = minOf(left + lp.width, r.right) - maxOf(left, r.left)
        val ih = minOf(top + lp.height, r.bottom) - maxOf(top, r.top)
        if (iw <= 0 || ih <= 0) return 0f
        val inter = iw.toFloat() * ih
        val union = lp.width.toFloat() * lp.height + r.width().toFloat() * r.height() - inter
        return if (union <= 0f) 0f else inter / union
    }

    /** Efface un flou en fondu, puis le retire. */
    private fun leave(v: FrameLayout) {
        val gen = layerGen
        leaving++
        v.animate().cancel()
        v.animate().alpha(0f).setDuration(FADE_OUT_MS).withEndAction {
            if (gen != layerGen) return@withEndAction
            leaving--
            layer?.removeView(v)
            if (blurViews.isEmpty() && leaving <= 0 && curtain?.visibility != View.VISIBLE && !curtainFading) removeLayer()
        }.start()
    }

    /** Plus aucun flou ni rideau (page quittee, ecran eteint). */
    fun clearBlurs(): Unit = ui {
        curtainUntil = 0L
        removeLayer()
    }

    /** La fenetre des flous, creee au besoin. */
    private fun host(): FrameLayout? = layer ?: FrameLayout(ctx).let { v ->
        if (add(v, layerParams())) {
            layer = v
            v
        } else {
            null
        }
    }

    private fun removeLayer() {
        main.removeCallbacks(hideCurtainLater)
        layerGen++
        leaving = 0
        curtainFading = false
        layer?.let {
            it.removeAllViews()
            remove(it)
        }
        layer = null
        curtain = null
        curtainEdge = null
        blurViews.clear()
        blurCount = 0
    }

    /** La page vient de defiler : les flous la suivent, image par image, jusqu'a la fin du defilement. */
    fun onScroll(): Unit = ui { follow() }

    private fun follow() {
        if (ticking || (blurViews.isEmpty() && SystemClock.uptimeMillis() >= curtainUntil)) return
        ticking = true
        Choreographer.getInstance().postFrameCallback(frame)
    }

    /**
     * La page a des images floutees (appele a chaque analyse qui en trouve) : jusqu'a `until`, ce qui entre a
     * l'ecran en defilant est couvert tant que ce n'est pas analyse. `bounds` : la fenetre de l'appli.
     */
    fun armCurtain(until: Long, bounds: Rect) {
        pageBounds = Rect(bounds)
        curtainUntil = until
    }

    /** La meme page, toujours avec ses images floutees, se remet a defiler : le rideau reste arme. */
    fun extendCurtain(until: Long) {
        if (pageBounds != null && until > curtainUntil) curtainUntil = until
    }

    /** Ce qui etait a l'ecran a cet instant (uptimeMillis) vient d'etre analyse : le rideau ne couvre plus que la suite. */
    fun setAnalyzed(at: Long) {
        analyzedAt = at
        ui { placeCurtain(SystemClock.uptimeMillis()) }
    }

    /** Pose le rideau sur la bande entree a l'ecran depuis la derniere analyse, ou le retire. */
    private fun placeCurtain(now: Long) {
        main.removeCallbacks(hideCurtainLater)
        val bounds = pageBounds
        val last = track.lastAt()
        var band: Rect? = null
        var fromBottom = true
        // (Rideau sur toute la liste : pas de degrade, il deborderait sur l'en-tete de la page.)
        var full = false
        if (bounds != null && now < curtainUntil && last > analyzedAt && now - last < CURTAIN_MAX_MS) {
            // Chemin fait depuis la derniere analyse par la liste qui tient le milieu de la page.
            val s = track.moved(Box(bounds.left, bounds.top, bounds.right, bounds.bottom), analyzedAt, now)
            val area = s.area?.let { Rect(it.left, it.top, it.right, it.bottom) } ?: Rect(bounds)
            if (area.intersect(bounds) && abs(s.dy) >= dp(8) && abs(s.dy) >= abs(s.dx)) {
                fromBottom = s.dy < 0
                band = if (fromBottom) Rect(area.left, maxOf(area.top, area.bottom + s.dy), area.right, area.bottom)
                else Rect(area.left, area.top, area.right, minOf(area.bottom, area.top + s.dy))
                full = band.height() >= area.height()
            }
        }
        if (band == null) {
            val body = curtain
            if (body != null && body.visibility == View.VISIBLE && !curtainFading) {
                // Le rideau se leve en fondu (il disparaissait d'un coup).
                curtainFading = true
                val gen = layerGen
                curtainEdge?.animate()?.alpha(0f)?.setDuration(FADE_OUT_MS)?.start()
                body.animate().alpha(0f).setDuration(FADE_OUT_MS).withEndAction {
                    if (gen != layerGen) return@withEndAction
                    curtainFading = false
                    body.visibility = View.GONE
                    curtainEdge?.visibility = View.GONE
                    if (blurViews.isEmpty() && leaving <= 0) removeLayer()
                }.start()
            } else if (!curtainFading && blurViews.isEmpty() && leaving <= 0) {
                removeLayer()
            }
            return
        }
        if (curtainFading) {
            curtainFading = false
            curtain?.animate()?.cancel()
            curtainEdge?.animate()?.cancel()
        }
        val host = host() ?: return
        val body = curtain ?: View(ctx).also {
            it.setBackgroundColor(CURTAIN)
            host.addView(it, FrameLayout.LayoutParams(1, 1))
            curtain = it
        }
        // Bord en degrade du cote de la page deja analysee : le voile ne finit pas par un trait net.
        val edge = curtainEdge ?: View(ctx).also {
            it.background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(Color.TRANSPARENT, CURTAIN))
            host.addView(it, FrameLayout.LayoutParams(1, dp(40)))
            curtainEdge = it
        }
        host.getLocationOnScreen(layerOrigin)
        size(body, band.width(), maxOf(1, band.height()))
        body.translationX = (band.left - layerOrigin[0]).toFloat()
        body.translationY = (band.top - layerOrigin[1]).toFloat()
        body.alpha = 1f
        edge.alpha = 1f
        body.visibility = View.VISIBLE
        size(edge, band.width(), dp(40))
        edge.translationX = body.translationX
        edge.translationY = (if (fromBottom) band.top - dp(40) else band.bottom) - layerOrigin[1].toFloat()
        edge.scaleY = if (fromBottom) 1f else -1f
        edge.visibility = if (full) View.GONE else View.VISIBLE
        // Filet : sans nouvelle analyse (capture refusee...), le rideau part de lui-meme.
        main.postDelayed(hideCurtainLater, CURTAIN_MAX_MS - (now - last) + 20)
    }

    private fun size(v: View, w: Int, h: Int) {
        val lp = v.layoutParams
        if (lp.width != w || lp.height != h) {
            lp.width = w
            lp.height = h
            v.layoutParams = lp
        }
    }

    private val frame = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            val now = SystemClock.uptimeMillis()
            for (v in blurViews) (v.tag as? BlurItem)?.let { place(v, it, now) }
            placeCurtain(now)
            // (Quelques images de plus apres le dernier pas : la position revient alors au chemin annonce par
            // l'appli, voir ScrollTrack.)
            if ((layer != null || now < curtainUntil) && track.active(now - 3 * FRAME_MS)) {
                Choreographer.getInstance().postFrameCallback(this)
            } else {
                ticking = false
            }
        }
    }

    /** Pose le flou a sa place : celle de sa capture, deplacee d'autant que la page a defile depuis. */
    private fun place(v: FrameLayout, item: BlurItem, now: Long) {
        val r = item.rect
        var x = r.left
        var y = r.top
        var visible = true
        var clipped = false
        if (item.follows) {
            val s = track.moved(Box(r.left, r.top, r.right, r.bottom), item.at, now)
            x += s.dx
            y += s.dy
            // Sorti de la liste qui defile (passe sous l'en-tete de la page) : la part qui depasse n'est pas dessinee.
            val area = s.area
            if (area != null && !s.isZero) {
                clip.set(area.left - x, area.top - y, area.right - x, area.bottom - y)
                visible = clip.intersect(0, 0, r.width(), r.height())
                clipped = visible
            }
        }
        v.clipBounds = if (clipped) clip else null
        layer?.getLocationOnScreen(layerOrigin)
        v.translationX = (x - layerOrigin[0]).toFloat()
        v.translationY = (y - layerOrigin[1]).toFloat()
        val wanted = if (visible) View.VISIBLE else View.INVISIBLE
        if (v.visibility != wanted) v.visibility = wanted
    }

    private fun createBlurView(): FrameLayout {
        val frame = FrameLayout(ctx)
        val img = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.FIT_XY
            setColorFilter(Color.argb(BlurStrength.IMAGE_VEIL, 12, 14, 16))
        }
        frame.addView(img, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val label = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        label.addView(text("Contenu masqué", 14f, Color.WHITE, bold = true))
        label.addView(text(Messages.pick(), 12f, Color.parseColor("#DDE3E7")).apply { setPadding(0, dp(4), 0, 0) })
        frame.addView(label, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        return frame
    }

    private fun bindBlur(v: FrameLayout, item: BlurItem) {
        val old = v.tag as? BlurItem
        v.tag = item
        val w = maxOf(1, item.rect.width())
        val h = maxOf(1, item.rect.height())
        val lp = v.layoutParams as FrameLayout.LayoutParams
        if (lp.width != w || lp.height != h) {
            lp.width = w
            lp.height = h
            v.layoutParams = lp
        }
        if (old?.bitmap !== item.bitmap) {
            val img = v.getChildAt(0) as ImageView
            if (old != null && v.alpha > 0.9f) {
                // La nouvelle image du flou remplace l'ancienne en fondu (sur une video, le flou changeait par a-coups).
                val cross = TransitionDrawable(arrayOf(BitmapDrawable(ctx.resources, old.bitmap), BitmapDrawable(ctx.resources, item.bitmap)))
                img.setImageDrawable(cross)
                cross.startTransition(CROSS_MS)
            } else {
                img.setImageBitmap(item.bitmap)
            }
        }
        val label = v.getChildAt(1) as LinearLayout
        label.visibility = if (w >= dp(150) && h >= dp(90)) View.VISIBLE else View.GONE
        label.getChildAt(1).visibility = if (h >= dp(140)) View.VISIBLE else View.GONE
    }

    private fun layerParams() = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        fitInsetsTypes = 0
        title = "FocusBlur"
    }

    // --- Bouclier plein ecran (le temps d'analyser une nouvelle page) ---

    fun setLastFrame(bitmap: Bitmap?, bounds: Rect) {
        val copy = Rect(bounds)
        ui {
            lastFrame = bitmap
            lastFrameBounds = copy
        }
    }

    /** L'image gardee pour le bouclier ne correspond plus a ce qui est a l'ecran (autre appli, ecran eteint). */
    fun forgetFrame(): Unit = ui {
        lastFrame = null
        lastFrameBounds = null
        // Autre page, autre appli : le bouclier repart de zero.
        shieldRuns = 0
        shieldRestUntil = 0L
    }

    fun showShield(): Unit = ui { applyShield() }

    private fun applyShield() {
        val bounds = lastFrameBounds ?: return
        if (SystemClock.uptimeMillis() < shieldRestUntil) return
        main.removeCallbacks(autoHideShield)
        main.postDelayed(autoHideShield, SHIELD_MAX_MS)
        val existing = shield
        if (existing != null) {
            lastFrame?.let { existing.setImageBitmap(it) }
            runCatching { wm.updateViewLayout(existing, params(bounds)) }
            return
        }
        val v = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.FIT_XY
            setBackgroundColor(Color.parseColor("#FF14181B"))
            lastFrame?.let { setImageBitmap(it) }
            setColorFilter(Color.argb(BlurStrength.SHIELD_VEIL, 12, 14, 16))
        }
        if (add(v, params(bounds))) {
            shield = v
            main.postDelayed(endShieldRun, SHIELD_RUN_MS)
        }
        shieldShown = shield != null
    }

    /** Retire par l'analyse (cas normal : elle a fini, la page ne bouge plus). */
    fun hideShield(): Unit = ui {
        if (shield != null) shieldRuns = 0
        removeShield()
    }

    private fun removeShield() {
        main.removeCallbacks(autoHideShield)
        main.removeCallbacks(endShieldRun)
        shield?.let { remove(it) }
        shield = null
        shieldShown = false
    }

    fun isShieldShown() = shieldShown

    // --- Page de blocage ---

    fun showBlock(kind: Kind, message: String, days: Int, onHome: () -> Unit, onSos: () -> Unit) {
        // Marque tout de suite (evite deux pages de blocage si deux fils la demandent en meme temps).
        blockShown = true
        ui { applyBlock(kind, message, days, onHome, onSos) }
    }

    private fun applyBlock(kind: Kind, message: String, days: Int, onHome: () -> Unit, onSos: () -> Unit) {
        block?.let { remove(it) }
        block = null
        val root = FrameLayout(ctx).apply { setBackgroundColor(BG) }
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(28), dp(24), dp(28), dp(24))
        }
        col.addView(text("◎", 64f, ACCENT))
        col.addView(text(kind.title, 26f, Color.WHITE, bold = true).apply { setPadding(0, dp(12), 0, 0) })
        col.addView(text(message, 17f, Color.parseColor("#D5DBE0")).apply {
            setPadding(0, dp(16), 0, 0)
            setLineSpacing(0f, 1.2f)
        })
        if (days >= 1) {
            col.addView(text("${Messages.daysLabel(days)} sans rechute", 14f, Color.parseColor("#8E989F")).apply {
                setPadding(0, dp(12), 0, 0)
            })
        }
        col.addView(button("Retour à l'accueil", filled = true) { hideBlock(); onHome() }, buttonParams(top = 36))
        col.addView(button("J'ai envie", filled = false) { hideBlock(); onSos() }, buttonParams(top = 12))
        root.addView(col, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            fitInsetsTypes = 0
            title = "FocusBlock"
        }
        if (add(root, lp)) block = root
        blockShown = block != null
    }

    fun hideBlock(): Unit = ui {
        block?.let { remove(it) }
        block = null
        blockShown = false
    }

    fun clearAll() {
        clearBlurs()
        hideShield()
        hideBlock()
    }

    // --- Utilitaires ---

    /** Fenetre du bouclier : a la place de la fenetre de l'appli, et les touchers passent a travers. */
    private fun params(r: Rect): WindowManager.LayoutParams = WindowManager.LayoutParams(
        maxOf(1, r.width()), maxOf(1, r.height()),
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        x = r.left
        y = r.top
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        fitInsetsTypes = 0
        title = "FocusShield"
    }

    private fun add(v: View, lp: WindowManager.LayoutParams): Boolean = try {
        wm.addView(v, lp)
        true
    } catch (t: Throwable) {
        Log.w(TAG, "addView", t)
        false
    }

    private fun remove(v: View) {
        try {
            wm.removeViewImmediate(v)
        } catch (_: Throwable) {
        }
    }

    private fun dp(v: Int): Int = (v * ctx.resources.displayMetrics.density).toInt()

    private fun text(s: String, sp: Float, color: Int, bold: Boolean = false) = TextView(ctx).apply {
        text = s
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        gravity = Gravity.CENTER
        if (bold) typeface = Typeface.DEFAULT_BOLD
        setShadowLayer(4f, 0f, 1f, Color.argb(160, 0, 0, 0))
    }

    private fun button(label: String, filled: Boolean, onClick: () -> Unit) = TextView(ctx).apply {
        text = label
        gravity = Gravity.CENTER
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(if (filled) Color.parseColor("#05140C") else Color.WHITE)
        setPadding(dp(16), dp(14), dp(16), dp(14))
        background = GradientDrawable().apply {
            cornerRadius = dp(14).toFloat()
            if (filled) setColor(ACCENT) else {
                setColor(Color.TRANSPARENT)
                setStroke(dp(1), Color.parseColor("#5A646B"))
            }
        }
        isClickable = true
        setOnClickListener { onClick() }
    }

    private fun buttonParams(top: Int) = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        topMargin = dp(top)
    }
}
