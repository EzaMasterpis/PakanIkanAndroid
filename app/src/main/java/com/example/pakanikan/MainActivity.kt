@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.example.pakanikan

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(colorScheme = Warna) { AplikasiPakan() }
        }
    }
}

/* ---------- Warna ---------- */
private val Warna = lightColorScheme(
    primary = Color(0xFF00696E),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFCCEDEE),
    onPrimaryContainer = Color(0xFF002022),
    secondaryContainer = Color(0xFFCCEDEE),
    background = Color(0xFFF5F9F9),
    surface = Color(0xFFF5F9F9),
    surfaceContainer = Color.White,
    surfaceContainerHighest = Color.White,
)
private val Hijau = Color(0xFF2E7D32)
private val Merah = Color(0xFFC62828)

/* ---------- Model data ---------- */
data class Jadwal(
    val id: Int, val jam: Int, val menit: Int,
    val hari: Set<String>, val porsi: String, val aktif: Boolean = true
)
data class Riwayat(
    val tanggal: String, val jam: String, val jenis: String,
    val porsi: String, val berhasil: Boolean
)
data class StatusPerangkat(val nama: String, val kode: String, val online: Boolean, val terakhir: String?)

private val SemuaHari = listOf("Sen", "Sel", "Rab", "Kam", "Jum", "Sab", "Min")
private val SemuaPorsi = listOf("Kecil", "Sedang", "Besar")
private val Indo = Locale.forLanguageTag("id-ID")

private fun format(pola: String, tgl: Date = Date()) = SimpleDateFormat(pola, Indo).format(tgl)
private fun hariIni() = format("dd MMM yyyy")
private fun teksJam(j: Int, m: Int) = "%02d:%02d".format(j, m)
private fun kapital(t: String) = t.replaceFirstChar { it.uppercase() }

/* ---------- Koneksi ke API Laravel ---------- */
object Api {
    // GANTI dengan IP laptop (hasil ipconfig, IPv4 WiFi). Contoh: http://192.168.1.5:8000/api
    const val BASE_URL = "http://192.168.8.10:8000/api"

    class ApiError(val kode: Int, pesan: String) : Exception(pesan)

    private suspend fun panggil(metode: String, path: String, body: String? = null): String =
        withContext(Dispatchers.IO) {
            val c = URL(BASE_URL + path).openConnection() as HttpURLConnection
            try {
                c.requestMethod = metode
                c.connectTimeout = 5000
                c.readTimeout = 8000
                c.setRequestProperty("Accept", "application/json")
                if (body != null) {
                    c.doOutput = true
                    c.setRequestProperty("Content-Type", "application/json")
                    c.outputStream.use { it.write(body.toByteArray()) }
                }
                val kode = c.responseCode
                val aliran = if (kode in 200..299) c.inputStream else c.errorStream
                val teks = aliran?.bufferedReader()?.use { it.readText() } ?: ""
                if (kode !in 200..299) {
                    val pesan = try { JSONObject(teks).optString("message", "Error $kode") }
                    catch (e: Exception) { "Error $kode" }
                    throw ApiError(kode, pesan)
                }
                teks
            } finally {
                c.disconnect()
            }
        }

    suspend fun status(): StatusPerangkat {
        val o = JSONObject(panggil("GET", "/device"))
        return StatusPerangkat(
            o.optString("device_name"), o.optString("device_code"),
            o.optBoolean("online"), if (o.isNull("last_seen")) null else o.optString("last_seen")
        )
    }

    suspend fun beriPakan(porsi: String) {
        panggil("POST", "/feed", JSONObject().put("portion", porsi.lowercase()).toString())
    }

    suspend fun ambilJadwal(): List<Jadwal> {
        val arr = JSONArray(panggil("GET", "/schedules"))
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val jm = o.getString("feeding_time").split(":")
            Jadwal(
                id = o.getInt("id"), jam = jm[0].toInt(), menit = jm[1].toInt(),
                hari = o.getString("days_of_week").split(",")
                    .mapNotNull { SemuaHari.getOrNull(it.trim().toInt() - 1) }.toSet(),
                porsi = kapital(o.getString("portion")), aktif = o.optBoolean("is_active", true)
            )
        }
    }

    suspend fun simpanJadwal(j: Jadwal) {
        val body = JSONObject()
            .put("feeding_time", teksJam(j.jam, j.menit))
            .put("days_of_week", SemuaHari.filter { it in j.hari }
                .joinToString(",") { (SemuaHari.indexOf(it) + 1).toString() })
            .put("portion", j.porsi.lowercase())
            .put("is_active", j.aktif)
            .toString()
        if (j.id == 0) panggil("POST", "/schedules", body) else panggil("PUT", "/schedules/${j.id}", body)
    }

    suspend fun ubahAktif(id: Int, aktif: Boolean) {
        panggil("PUT", "/schedules/$id", JSONObject().put("is_active", aktif).toString())
    }

    suspend fun hapusJadwal(id: Int) { panggil("DELETE", "/schedules/$id") }

    suspend fun ambilRiwayat(): List<Riwayat> {
        val arr = JSONArray(panggil("GET", "/logs"))
        // Server mengirim waktu dalam UTC; diubah ke zona waktu HP
        val utc = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val waktu = try { utc.parse(o.getString("feeding_datetime").take(19)) } catch (e: Exception) { null } ?: Date()
            Riwayat(
                tanggal = format("dd MMM yyyy", waktu), jam = format("HH:mm", waktu),
                jenis = kapital(o.getString("feeding_type")), porsi = kapital(o.optString("portion")),
                berhasil = o.getString("status") == "berhasil"
            )
        }
    }
}

enum class Layar { BERANDA, DETAIL, JADWAL, FORM_JADWAL, RIWAYAT, FILTER }

/* ---------- Kerangka aplikasi + navbar ---------- */
@Composable
fun AplikasiPakan() {
    val scope = rememberCoroutineScope()
    val konteks = LocalContext.current

    var layar by remember { mutableStateOf(Layar.BERANDA) }
    var status by remember { mutableStateOf<StatusPerangkat?>(null) } // null = server tak terjangkau
    var diedit by remember { mutableStateOf<Jadwal?>(null) }
    var hanyaHariIni by remember { mutableStateOf(false) }
    var daftarJadwal by remember { mutableStateOf(listOf<Jadwal>()) }
    var daftarRiwayat by remember { mutableStateOf(listOf<Riwayat>()) }
    var memuat by remember { mutableStateOf(false) }

    fun pesan(t: String) = Toast.makeText(konteks, t, Toast.LENGTH_SHORT).show()

    // Menjalankan pekerjaan jaringan dan menampilkan pesan kalau gagal
    suspend fun aman(blok: suspend () -> Unit) {
        try {
            blok()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Api.ApiError) {
            pesan(e.message ?: "Gagal")
        } catch (e: IOException) {
            pesan("Tidak bisa terhubung ke server. Cek WiFi dan alamat API.")
        } catch (e: Exception) {
            pesan("Gagal: ${e.message}")
        }
    }
    fun jalankan(blok: suspend () -> Unit) { scope.launch { aman(blok) } }

    suspend fun muatStatus() {
        status = try { Api.status() } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
    }

    // Cek status perangkat tiap 5 detik
    LaunchedEffect(Unit) {
        while (true) { muatStatus(); delay(5000) }
    }
    // Muat data saat membuka halaman
    LaunchedEffect(layar) {
        when (layar) {
            Layar.JADWAL -> { memuat = true; aman { daftarJadwal = Api.ambilJadwal() }; memuat = false }
            Layar.RIWAYAT -> {
                memuat = true; aman { daftarRiwayat = Api.ambilRiwayat() }; memuat = false
                while (true) {
                    delay(3000)
                    try { daftarRiwayat = Api.ambilRiwayat() }
                    catch (e: CancellationException) { throw e }
                    catch (e: Exception) { /* diam, coba lagi 3 detik lagi */ }
                }
            }
            else -> {}
        }
    }

    val tabAktif = when (layar) {
        Layar.BERANDA, Layar.DETAIL -> Layar.BERANDA
        Layar.JADWAL, Layar.FORM_JADWAL -> Layar.JADWAL
        Layar.RIWAYAT, Layar.FILTER -> Layar.RIWAYAT
    }
    val induk = when (layar) {
        Layar.DETAIL -> Layar.BERANDA
        Layar.FORM_JADWAL -> Layar.JADWAL
        Layar.FILTER -> Layar.RIWAYAT
        else -> Layar.BERANDA
    }
    BackHandler(enabled = layar != Layar.BERANDA) { layar = induk }

    Scaffold(
        bottomBar = {
            NavigationBar {
                listOf(
                    Triple(Layar.BERANDA, "🏠", "Beranda"),
                    Triple(Layar.JADWAL, "⏰", "Jadwal"),
                    Triple(Layar.RIWAYAT, "📋", "Riwayat"),
                ).forEach { (tujuan, ikon, label) ->
                    NavigationBarItem(
                        selected = tabAktif == tujuan,
                        onClick = { layar = tujuan },
                        icon = { Text(ikon, fontSize = 20.sp) },
                        label = { Text(label) }
                    )
                }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            when (layar) {
                Layar.BERANDA -> Beranda(
                    status = status,
                    onBeriPakan = { porsi ->
                        jalankan { Api.beriPakan(porsi); pesan("Perintah pakan $porsi dikirim ke perangkat") }
                    },
                    onCekStatus = { layar = Layar.DETAIL }
                )

                Layar.DETAIL -> DetailPerangkat(
                    status = status,
                    onKembali = { layar = Layar.BERANDA },
                    onPerbarui = { jalankan { muatStatus() } }
                )

                Layar.JADWAL -> HalamanJadwal(
                    daftar = daftarJadwal,
                    memuat = memuat,
                    onTambah = { diedit = null; layar = Layar.FORM_JADWAL },
                    onEdit = { diedit = it; layar = Layar.FORM_JADWAL },
                    onAktif = { j, aktif ->
                        jalankan { Api.ubahAktif(j.id, aktif); daftarJadwal = Api.ambilJadwal() }
                    },
                    onHapus = { j ->
                        jalankan { Api.hapusJadwal(j.id); daftarJadwal = Api.ambilJadwal() }
                    }
                )

                Layar.FORM_JADWAL -> FormJadwal(
                    awal = diedit,
                    onBatal = { layar = Layar.JADWAL },
                    onSimpan = { baru ->
                        jalankan { Api.simpanJadwal(baru); layar = Layar.JADWAL }
                    }
                )

                Layar.RIWAYAT -> HalamanRiwayat(
                    daftar = if (hanyaHariIni) daftarRiwayat.filter { it.tanggal == hariIni() }
                    else daftarRiwayat,
                    memuat = memuat,
                    labelFilter = if (hanyaHariIni) hariIni() else "Semua Tanggal",
                    onFilter = { layar = Layar.FILTER },
                    onTampilkanSemua = { hanyaHariIni = false }
                )

                Layar.FILTER -> FilterTanggal(
                    awal = hanyaHariIni,
                    onBatal = { layar = Layar.RIWAYAT },
                    onTerapkan = { hanyaHariIni = it; layar = Layar.RIWAYAT }
                )
            }
        }
    }
}

/* ---------- Komponen bersama ---------- */
@Composable
fun Judul(teks: String, onKembali: (() -> Unit)? = null) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (onKembali != null) {
            TextButton(onClick = onKembali) { Text("‹", fontSize = 28.sp) }
        }
        Text(teks, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
    }
}

@Composable
fun Kartu(onClick: (() -> Unit)? = null, isi: @Composable ColumnScope.() -> Unit) {
    val bentuk = RoundedCornerShape(16.dp)
    val konten: @Composable () -> Unit = {
        Column(
            Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            content = isi
        )
    }
    if (onClick == null) {
        Surface(Modifier.fillMaxWidth(), shape = bentuk, color = Color.White,
            shadowElevation = 1.dp, content = konten)
    } else {
        Surface(onClick = onClick, modifier = Modifier.fillMaxWidth(), shape = bentuk,
            color = Color.White, shadowElevation = 1.dp, content = konten)
    }
}

@Composable
fun Label(teks: String, warna: Color) {
    Surface(color = warna.copy(alpha = 0.12f), shape = RoundedCornerShape(50)) {
        Text(teks, color = warna, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
    }
}

@Composable
fun PilihPorsi(terpilih: String, onPilih: (String) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SemuaPorsi.forEach {
            FilterChip(selected = it == terpilih, onClick = { onPilih(it) }, label = { Text(it) })
        }
    }
}

@Composable
fun DuaTombol(teksUtama: String, aktif: Boolean = true, onBatal: () -> Unit, onUtama: () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedButton(onClick = onBatal, modifier = Modifier.weight(1f)) { Text("Batal") }
        Button(onClick = onUtama, enabled = aktif, modifier = Modifier.weight(1f)) { Text(teksUtama) }
    }
}

/* ---------- 1. Beranda ---------- */
@Composable
fun LabelStatus(status: StatusPerangkat?) {
    when {
        status == null -> Label("● Server tidak terjangkau", Merah)
        status.online -> Label("● Online", Hijau)
        else -> Label("● Offline", Merah)
    }
}

@Composable
fun Beranda(status: StatusPerangkat?, onBeriPakan: (String) -> Unit, onCekStatus: () -> Unit) {
    var porsi by remember { mutableStateOf("Sedang") }
    val online = status?.online == true

    Judul("🐟 Pakan Lele")
    Kartu {
        Text("Status Perangkat", fontWeight = FontWeight.Bold)
        LabelStatus(status)
    }
    Kartu {
        Text("Kontrol Pakan", fontWeight = FontWeight.Bold)
        PilihPorsi(porsi) { porsi = it }
        Button(
            onClick = { onBeriPakan(porsi) },
            enabled = online,
            modifier = Modifier.fillMaxWidth().height(52.dp)
        ) { Text("Beri Pakan Sekarang") }
        if (!online) Text(
            if (status == null) "Tidak bisa menghubungi server." else "Perangkat tidak terhubung.",
            color = Merah
        )
    }
    OutlinedButton(onClick = onCekStatus, modifier = Modifier.fillMaxWidth()) {
        Text("Cek Status Perangkat")
    }
}

@Composable
fun DetailPerangkat(status: StatusPerangkat?, onKembali: () -> Unit, onPerbarui: () -> Unit) {
    Judul("Status Perangkat", onKembali)
    LabelStatus(status)
    Kartu {
        Text("Koneksi Perangkat", fontWeight = FontWeight.Bold)
        Text("Nama: ${status?.nama ?: "-"}")
        Text("Kode: ${status?.kode ?: "-"}")
        Text("Terakhir aktif: ${status?.terakhir ?: "-"}")
    }
    Button(onClick = onPerbarui, modifier = Modifier.fillMaxWidth()) { Text("Perbarui Status") }
}

/* ---------- 2. Jadwal ---------- */
@Composable
fun HalamanJadwal(
    daftar: List<Jadwal>, memuat: Boolean, onTambah: () -> Unit, onEdit: (Jadwal) -> Unit,
    onAktif: (Jadwal, Boolean) -> Unit, onHapus: (Jadwal) -> Unit
) {
    var akanDihapus by remember { mutableStateOf<Jadwal?>(null) }

    Judul("Jadwal")
    if (memuat && daftar.isEmpty()) Text("Memuat...")
    else if (daftar.isEmpty()) Text("Belum ada jadwal.")
    daftar.sortedBy { it.jam * 60 + it.menit }.forEach { j ->
        Kartu(onClick = { onEdit(j) }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(teksJam(j.jam, j.menit), fontSize = 28.sp, fontWeight = FontWeight.Bold)
                    Text(if (j.hari.size == 7) "Setiap hari"
                    else SemuaHari.filter { it in j.hari }.joinToString(", "))
                    Text("Porsi ${j.porsi}")
                }
                Switch(checked = j.aktif, onCheckedChange = { onAktif(j, it) })
            }
            TextButton(onClick = { akanDihapus = j }) { Text("Hapus", color = Merah) }
        }
    }
    Button(onClick = onTambah, modifier = Modifier.fillMaxWidth()) { Text("Tambah Jadwal") }

    akanDihapus?.let { j ->
        AlertDialog(
            onDismissRequest = { akanDihapus = null },
            title = { Text("Hapus Jadwal") },
            text = { Text("Hapus jadwal pukul ${teksJam(j.jam, j.menit)}?") },
            confirmButton = {
                TextButton(onClick = { onHapus(j); akanDihapus = null }) { Text("Ya") }
            },
            dismissButton = { TextButton(onClick = { akanDihapus = null }) { Text("Tidak") } }
        )
    }
}

@Composable
fun FormJadwal(awal: Jadwal?, onBatal: () -> Unit, onSimpan: (Jadwal) -> Unit) {
    val waktu = rememberTimePickerState(awal?.jam ?: 7, awal?.menit ?: 0, is24Hour = true)
    var hari by remember { mutableStateOf(awal?.hari ?: SemuaHari.toSet()) }
    var porsi by remember { mutableStateOf(awal?.porsi ?: "Sedang") }

    Judul(if (awal == null) "Tambah Jadwal" else "Edit Jadwal", onBatal)
    Kartu {
        Text("Waktu Pemberian Pakan", fontWeight = FontWeight.Bold)
        TimeInput(state = waktu, modifier = Modifier.align(Alignment.CenterHorizontally))
    }
    Kartu {
        Text("Pengulangan", fontWeight = FontWeight.Bold)
        SemuaHari.chunked(4).forEach { baris ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                baris.forEach { h ->
                    FilterChip(
                        selected = h in hari,
                        onClick = { hari = if (h in hari) hari - h else hari + h },
                        label = { Text(h) }
                    )
                }
            }
        }
        if (hari.isEmpty()) Text("Pilih minimal satu hari.", color = Merah)
    }
    Kartu {
        Text("Porsi", fontWeight = FontWeight.Bold)
        PilihPorsi(porsi) { porsi = it }
    }
    DuaTombol("Simpan", aktif = hari.isNotEmpty(), onBatal = onBatal) {
        onSimpan(
            Jadwal(awal?.id ?: 0, waktu.hour, waktu.minute, hari, porsi, awal?.aktif ?: true)
        )
    }
}

/* ---------- 3. Riwayat ---------- */
@Composable
fun HalamanRiwayat(
    daftar: List<Riwayat>, memuat: Boolean, labelFilter: String,
    onFilter: () -> Unit, onTampilkanSemua: () -> Unit
) {
    Judul("Riwayat")
    OutlinedButton(onClick = onFilter) { Text("📅 $labelFilter") }
    if (memuat && daftar.isEmpty()) Text("Memuat...")
    else if (daftar.isEmpty()) {
        Kartu {
            Text("Belum ada riwayat", textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            Button(onClick = onTampilkanSemua, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                Text("Tampilkan Semua")
            }
        }
    }
    daftar.forEach { r ->
        Kartu {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(r.jam, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    Text("${r.tanggal} • ${r.jenis} • ${r.porsi}")
                }
                Label(if (r.berhasil) "Berhasil" else "Gagal", if (r.berhasil) Hijau else Merah)
            }
        }
    }
}

@Composable
fun FilterTanggal(awal: Boolean, onBatal: () -> Unit, onTerapkan: (Boolean) -> Unit) {
    var hanyaHariIni by remember { mutableStateOf(awal) }

    Judul("Filter Tanggal", onBatal)
    listOf(false to "Semua Tanggal", true to "Hari Ini").forEach { (nilai, teks) ->
        Kartu(onClick = { hanyaHariIni = nilai }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = hanyaHariIni == nilai, onClick = { hanyaHariIni = nilai })
                Text(teks)
            }
        }
    }
    DuaTombol("Terapkan", onBatal = onBatal) { onTerapkan(hanyaHariIni) }
}