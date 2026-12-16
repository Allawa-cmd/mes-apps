package com.focus.guard.vpn

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import com.focus.core.Dns
import com.focus.core.DnsResolver
import com.focus.core.IpPacket
import com.focus.core.UdpDatagram
import com.focus.guard.admin.Guardian
import com.focus.guard.admin.Lockdown
import com.focus.guard.data.Store
import com.focus.guard.filter.BlockLog
import com.focus.guard.filter.Filters
import com.focus.guard.ui.MainActivity
import java.io.ByteArrayOutputStream
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URL
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * Filtre reseau local. Seules les requetes DNS passent par lui (rien d'autre n'est intercepte) :
 *  - site porno (liste Focus) -> "n'existe pas" ;
 *  - Google / YouTube / Bing / DuckDuckGo -> version filtree (SafeSearch, mode restreint) ;
 *  - le reste -> Cloudflare Famille (1.1.1.3), qui bloque aussi les sites adultes.
 * Les resolveurs DNS publics connus sont routes vers le filtre : une appli qui les interroge directement recoit
 * la meme reponse filtree, et leurs versions chiffrees (DNS sur HTTPS / TLS) ne passent pas.
 */
class FocusVpnService : VpnService() {

    companion object {
        private const val TAG = "FocusVpn"
        const val ACTION_STOP = "com.focus.guard.vpn.STOP"

        private const val TUN_V4 = "10.111.222.1"
        private const val DNS_V4 = "10.111.222.2"
        private const val TUN_V6 = "fd00:f0c5::1"
        private const val DNS_V6 = "fd00:f0c5::2"

        /** Cloudflare Famille, en IPv4 ; en IPv6 pour les reseaux mobiles sans IPv4. */
        private val UPSTREAMS_V4 = listOf("1.1.1.3", "1.0.0.3").map { InetAddress.getByName(it) }
        private val UPSTREAMS_V6 = listOf("2606:4700:4700::1113", "2606:4700:4700::1003").map { InetAddress.getByName(it) }

        /**
         * Dernier recours quand Cloudflare ne repond plus du tout (panne chez eux, reseau qui bloque leurs
         * adresses) : CleanBrowsing "Family", un autre service qui bloque lui aussi les sites adultes. Sans lui,
         * plus aucun site ne s'ouvrirait, et le verrou fort empeche de couper le filtre pour s'en sortir.
         */
        private val FALLBACK_V4 = listOf("185.228.168.168", "185.228.169.168").map { InetAddress.getByName(it) }

        /** Une requete qui a attendu plus longtemps que ca dans la file est abandonnee : le telephone l'a deja reposee. */
        private const val MAX_QUEUE_MS = 4000L

        /** Attente maximale d'une reponse en DNS classique, puis en DNS chiffre. */
        private const val UDP_BUDGET_MS = 1500
        private const val DOH_BUDGET_MS = 3000L

        /** Taille maximale d'une reponse renvoyee au telephone (un seul paquet, sous la limite de 1500 octets). */
        private const val MAX_REPLY = 1400
        private const val DOH_URL = "https://family.cloudflare-dns.com/dns-query"
        private val LOCAL_SUFFIXES = listOf(".lan", ".home", ".local", ".localdomain", ".internal", ".home.arpa")

        /** Resolveurs publics (DNS classique et DNS chiffre) inaccessibles pour les autres applis. */
        private val BLACKHOLES = listOf(
            "8.8.8.8/32", "8.8.4.4/32", "1.1.1.1/32", "1.0.0.1/32", "9.9.9.9/32", "149.112.112.112/32",
            "208.67.222.222/32", "208.67.220.220/32", "94.140.14.14/32", "94.140.15.15/32",
            "94.140.14.140/32", "94.140.14.141/32", "76.76.2.0/24", "76.76.10.0/24", "45.90.28.0/24",
            "45.90.30.0/24", "194.242.2.2/32", "185.222.222.222/32", "45.11.45.11/32", "64.6.64.6/32",
            "64.6.65.6/32", "77.88.8.8/32", "77.88.8.1/32", "223.5.5.5/32", "223.6.6.6/32",
            "119.29.29.29/32", "180.76.76.76/32", "84.200.69.80/32", "84.200.70.40/32",
            "2001:4860:4860::8888/128", "2001:4860:4860::8844/128", "2606:4700:4700::1111/128",
            "2606:4700:4700::1001/128", "2620:fe::fe/128", "2620:fe::9/128", "2620:119:35::35/128",
            "2620:119:53::53/128", "2a10:50c0::ad1:ff/128", "2a10:50c0::ad2:ff/128", "2a07:e340::2/128",
        )

        @Volatile
        var running = false
            private set

        @Volatile
        var lastError: String? = null

        @Volatile
        private var instance: FocusVpnService? = null

        fun start(ctx: Context) {
            try {
                ctx.startService(Intent(ctx, FocusVpnService::class.java))
            } catch (t: Throwable) {
                lastError = t.message
                Log.w(TAG, "start", t)
            }
        }

        fun stop(ctx: Context) {
            // Arret direct si le service tourne dans ce processus (pas de demarrage en arriere-plan).
            instance?.let { s ->
                s.onMain {
                    s.shutdown()
                    s.stopSelf()
                }
                return
            }
            try {
                ctx.startService(Intent(ctx, FocusVpnService::class.java).setAction(ACTION_STOP))
            } catch (t: Throwable) {
                Log.w(TAG, "stop", t)
            }
        }
    }

    /** Tout l'etat du tunnel (ouverture, fermeture) se manipule sur le fil principal. */
    private val main = Handler(Looper.getMainLooper())
    private var tun: ParcelFileDescriptor? = null

    @Volatile
    private var output: FileOutputStream? = null
    private var reader: Thread? = null
    private val writeLock = Any()

    @Volatile
    private var pool: ExecutorService? = null

    @Volatile
    private var httpsPool: ExecutorService? = null

    @Volatile
    private var scheduler: ScheduledExecutorService? = null
    private var packageReceiver: BroadcastReceiver? = null

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() === Looper.getMainLooper()) block() else main.post(block)
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP || !Store.protectionEnabled) {
            shutdown()
            stopSelf()
            return START_NOT_STICKY
        }
        if (tun == null) establish()
        return START_STICKY
    }

    private fun establish() {
        try {
            val b = Builder()
                .setSession("Focus")
                .setMtu(1500)
                .setBlocking(true)
                .addAddress(TUN_V4, 32)
                .addDnsServer(DNS_V4)
                .addRoute(DNS_V4, 32)
            try {
                b.addAddress(TUN_V6, 128).addDnsServer(DNS_V6).addRoute(DNS_V6, 128)
            } catch (t: Throwable) {
                Log.w(TAG, "IPv6", t)
            }
            for (r in BLACKHOLES) {
                try {
                    b.addRoute(r.substringBefore('/'), r.substringAfter('/').toInt())
                } catch (_: Throwable) {
                }
            }
            // Focus lui-meme ne passe pas par le filtre (pas de boucle).
            try {
                b.addDisallowedApplication(packageName)
            } catch (_: Throwable) {
            }
            if (Build.VERSION.SDK_INT >= 29) b.setMetered(false)
            b.setConfigureIntent(
                PendingIntent.getActivity(
                    this, 0, Intent(this, MainActivity::class.java),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                ),
            )
            val fd = b.establish()
            if (fd == null) {
                lastError = "Autorisation VPN manquante"
                stopSelf()
                return
            }
            tun = fd
            output = FileOutputStream(fd.fileDescriptor)
            pool = Executors.newFixedThreadPool(8)
            httpsPool = Executors.newFixedThreadPool(4)
            running = true
            lastError = null
            val input = FileInputStream(fd.fileDescriptor)
            reader = Thread({ readLoop(input) }, "focus-dns").also { it.start() }
            startWatchdog()
            Log.i(TAG, "Filtre actif")
        } catch (t: Throwable) {
            lastError = t.message ?: t.javaClass.simpleName
            Log.e(TAG, "establish", t)
            shutdown()
            // Nouvel essai un peu plus tard (au demarrage du telephone, le reseau n'est pas toujours pret).
            main.postDelayed({ if (tun == null && instance === this && Store.protectionEnabled) establish() }, 15_000)
        }
    }

    private fun readLoop(input: FileInputStream) {
        val buf = ByteArray(32767)
        while (!Thread.currentThread().isInterrupted) {
            val n = try {
                input.read(buf)
            } catch (e: IOException) {
                break
            }
            if (n < 0) break
            if (n == 0) continue
            // Seul le DNS est traite, qu'il soit pose a notre serveur ou a un resolveur public route ici : la
            // reponse (filtree) repart avec l'adresse que l'appli avait interrogee. Tout le reste est jete, dont
            // le DNS chiffre de ces resolveurs.
            val pkt = IpPacket.parseUdp(buf, n) ?: continue
            if (pkt.dstPort != 53) continue
            val queuedAt = SystemClock.elapsedRealtime()
            try {
                pool?.execute {
                    // Reseau lent : les vieilles requetes ne font que retarder les nouvelles.
                    if (SystemClock.elapsedRealtime() - queuedAt <= MAX_QUEUE_MS) handleDns(pkt)
                }
            } catch (_: Throwable) {
            }
        }
        // La lecture s'est arretee sans qu'on l'ait demande (tunnel ferme par le systeme) : on le remonte. Sinon
        // toutes les questions DNS du telephone partiraient dans un tunnel que plus personne ne lit, et plus aucun
        // site ne s'ouvrirait jusqu'au redemarrage.
        val me = Thread.currentThread()
        main.post {
            if (reader === me) {
                Log.w(TAG, "Tunnel interrompu : relance")
                shutdown()
                if (Store.protectionEnabled && instance === this) establish()
            }
        }
    }

    /** Decision commune (module core, testee contre le vrai Cloudflare) : liste Focus, SafeSearch, serveur filtrant. */
    private val resolver = DnsResolver({ Filters.domains.isBlocked(it) }, ::forward)

    private fun handleDns(pkt: UdpDatagram) {
        try {
            val query = pkt.payload
            val q = Dns.parseQuery(query) ?: return
            val response: ByteArray = if (isLocalName(q.name)) {
                // Box Internet, imprimante... : seul le DNS du reseau local les connait.
                forwardLocal(query) ?: Dns.nxdomain(query, q)
            } else {
                val answer = resolver.resolve(query)
                answer?.blocked?.let { BlockLog.record(it) }
                // Aucun serveur joignable : une erreur plutot que le silence (l'appli n'attend pas pour rien).
                answer?.response ?: Dns.servFail(query, q)
            }
            val reply = IpPacket.buildUdpReply(pkt, response)
            synchronized(writeLock) { output?.write(reply) }
        } catch (t: Throwable) {
            Log.w(TAG, "dns", t)
        }
    }

    /** Apres un echec du DNS classique (port 53 bloque par certains Wi-Fi), on passe en HTTPS pendant 10 min. */
    @Volatile
    private var preferHttpsUntil = 0L

    /** Cloudflare injoignable par les deux chemins : le service de secours passe devant pendant 2 min. */
    @Volatile
    private var preferFallbackUntil = 0L

    /**
     * Une question coute au pire 1,5 s (DNS classique) + 3 s (DNS chiffre) + 1,5 s (secours), une seule fois : le
     * chemin qui a marche est ensuite essaye en premier.
     */
    private fun forward(query: ByteArray): ByteArray? {
        val now = SystemClock.elapsedRealtime()
        if (now < preferFallbackUntil) askFallback(query)?.let { return it }
        var httpsTried = false
        if (now < preferHttpsUntil) {
            httpsTried = true
            forwardHttps(query)?.let { return it }
            // Le DNS chiffre ne repond plus (autre reseau ?) : le DNS classique repasse devant.
            preferHttpsUntil = 0L
        }
        val udp = forwardUdp(query)
        if (udp != null) {
            // Reponse coupee (trop longue pour l'UDP) : le telephone la redemanderait en TCP, que le filtre ne
            // transporte pas, et le site ne s'ouvrirait jamais. On va chercher la reponse complete en HTTPS.
            if (Dns.isTruncated(udp) && !httpsTried) forwardHttps(query)?.takeIf { it.size <= MAX_REPLY }?.let { return it }
            return udp
        }
        if (!httpsTried) {
            val https = forwardHttps(query)
            if (https != null) {
                preferHttpsUntil = now + 10 * 60_000L
                return https
            }
        }
        val other = askFallback(query)
        if (other != null) {
            if (now >= preferFallbackUntil) Log.w(TAG, "Cloudflare injoignable : service de secours")
            preferFallbackUntil = now + 2 * 60_000L
        }
        return other
    }

    private fun forwardUdp(query: ByteArray): ByteArray? {
        try {
            // Serveurs muets : le DNS classique est bloque sur ce reseau, inutile d'essayer aussi en IPv6.
            return askUdp(query, UPSTREAMS_V4)
        } catch (_: IOException) {
            // Pas de route en IPv4 (reseau mobile tout IPv6) : les memes serveurs en IPv6.
        }
        return try {
            askUdp(query, UPSTREAMS_V6)
        } catch (_: IOException) {
            null
        }
    }

    private fun askFallback(query: ByteArray): ByteArray? = try {
        askUdp(query, FALLBACK_V4)
    } catch (_: IOException) {
        null
    }

    /**
     * Pose la question au premier serveur, puis au suivant des qu'un tiers du delai est passe sans reponse, et
     * rend la premiere reponse recue. Null : aucun n'a repondu a temps. IOException : aucune route vers eux.
     */
    @Throws(IOException::class)
    private fun askUdp(query: ByteArray, servers: List<InetAddress>): ByteArray? {
        val s = DatagramSocket()
        try {
            protect(s)
            val buf = ByteArray(4096)
            val start = SystemClock.elapsedRealtime()
            var next = 0
            var sent = 0
            var failure: IOException? = null
            var answer: ByteArray? = null
            var waiting = true
            while (waiting) {
                if (next < servers.size) {
                    try {
                        s.send(DatagramPacket(query, query.size, servers[next], 53))
                        sent++
                    } catch (e: IOException) {
                        failure = e
                    }
                    next++
                    if (sent == 0) {
                        if (next < servers.size) continue
                        throw failure ?: IOException("aucune route")
                    }
                }
                val left = UDP_BUDGET_MS - (SystemClock.elapsedRealtime() - start).toInt()
                if (left <= 0) {
                    waiting = false
                } else {
                    s.soTimeout = if (next < servers.size) minOf(left, UDP_BUDGET_MS / 3) else left
                    try {
                        val p = DatagramPacket(buf, buf.size)
                        s.receive(p)
                        // (Un paquet qui ne repond pas a cette question est ignore.)
                        if (p.length >= 12 && buf[0] == query[0] && buf[1] == query[1]) {
                            answer = buf.copyOf(p.length)
                            waiting = false
                        }
                    } catch (_: SocketTimeoutException) {
                        if (next >= servers.size) waiting = false
                    }
                }
            }
            return answer
        } finally {
            s.close()
        }
    }

    /**
     * Meme filtre Cloudflare Famille, en DNS chiffre (HTTPS, RFC 8484). Focus est exclu du VPN : pas de boucle.
     * La question part sur un fil a part et n'est attendue que 3 s : une connexion qui traine ne retient pas les
     * fils qui repondent aux autres applis.
     */
    private fun forwardHttps(query: ByteArray): ByteArray? {
        val p = httpsPool ?: return null
        val task = try {
            p.submit<ByteArray?> { askHttps(query) }
        } catch (_: RejectedExecutionException) {
            return null
        }
        return try {
            task.get(DOH_BUDGET_MS, TimeUnit.MILLISECONDS)
        } catch (_: Exception) {
            task.cancel(true)
            null
        }
    }

    private fun askHttps(query: ByteArray): ByteArray? = try {
        val conn = URL(DOH_URL).openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.connectTimeout = 2000
        conn.readTimeout = 2500
        conn.setRequestProperty("Content-Type", "application/dns-message")
        conn.setRequestProperty("Accept", "application/dns-message")
        // Identifiant a 0 (recommande pour le cache HTTP), remis ensuite.
        val body = query.copyOf().also {
            it[0] = 0
            it[1] = 0
        }
        conn.outputStream.use { it.write(body) }
        if (conn.responseCode != 200) {
            // (Flux d'erreur ferme : la connexion est rendue tout de suite.)
            conn.errorStream?.close()
            null
        } else {
            val resp = conn.inputStream.use { readCapped(it, 65_536) }
            if (resp == null || resp.size < 12) null else resp.also {
                it[0] = query[0]
                it[1] = query[1]
            }
        }
    } catch (_: Exception) {
        null
    }

    /** Lit une reponse, null si elle depasse `max` octets (une reponse DNS n'en fait jamais autant). */
    private fun readCapped(input: InputStream, max: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            if (out.size() > max) return null
        }
        return out.toByteArray()
    }

    private fun isLocalName(name: String) = !name.contains('.') ||
        LOCAL_SUFFIXES.any { name.endsWith(it) }

    private fun forwardLocal(query: ByteArray): ByteArray? {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return null
        val net = cm.activeNetwork ?: return null
        val servers = cm.getLinkProperties(net)?.dnsServers.orEmpty()
        // (Deux serveurs au plus, 1 s chacun : un nom local que la box ne connait pas ne doit pas retenir un fil.)
        for (server in servers.take(2)) {
            try {
                DatagramSocket().use { s ->
                    protect(s)
                    net.bindSocket(s)
                    s.soTimeout = 1000
                    s.send(DatagramPacket(query, query.size, server, 53))
                    val buf = ByteArray(4096)
                    val p = DatagramPacket(buf, buf.size)
                    s.receive(p)
                    return buf.copyOf(p.length)
                }
            } catch (_: IOException) {
            }
        }
        return null
    }

    /** Surveillance : remet la lecture d'ecran si on la coupe, met en pause les applis de contournement. */
    private fun startWatchdog() {
        if (scheduler != null) return
        scheduler = Executors.newSingleThreadScheduledExecutor().also {
            it.scheduleWithFixedDelay({
                try {
                    Guardian.tick(this)
                } catch (t: Throwable) {
                    Log.w(TAG, "watchdog", t)
                }
            }, 3, 10, TimeUnit.SECONDS)
        }
        val r = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                try {
                    scheduler?.execute {
                        try {
                            Lockdown.packagesChanged()
                            Lockdown.enforce(applicationContext)
                        } catch (t: Throwable) {
                            Log.w(TAG, "package", t)
                        }
                    }
                } catch (_: RejectedExecutionException) {
                    // Le filtre est en train de s'arreter.
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(this, r, filter, ContextCompat.RECEIVER_EXPORTED)
        packageReceiver = r
    }

    override fun onRevoke() {
        // Appele par le systeme sur un de ses fils : l'arret, lui, se fait sur le fil principal comme le reste.
        lastError = "Filtre coupé par le système"
        main.post {
            shutdown()
            stopSelf()
        }
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        shutdown()
        if (instance === this) instance = null
        super.onDestroy()
    }

    private fun shutdown() {
        running = false
        reader?.interrupt()
        reader = null
        try {
            tun?.close()
        } catch (_: Throwable) {
        }
        tun = null
        output = null
        pool?.shutdownNow()
        pool = null
        httpsPool?.shutdownNow()
        httpsPool = null
        scheduler?.shutdownNow()
        scheduler = null
        packageReceiver?.let {
            try {
                unregisterReceiver(it)
            } catch (_: Throwable) {
            }
        }
        packageReceiver = null
    }
}
