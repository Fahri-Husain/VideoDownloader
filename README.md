# Video Downloader (Android, Kotlin + Jetpack Compose)

Unduh banyak video sekaligus dari link embed beriklan dan simpan ke Galeri (`Movies/Downloader`).

## Cara build
1. Buka folder ini di **Android Studio** (Koala atau lebih baru, JDK 17), tunggu Gradle sync.
2. Sambungkan HP (Android 10+) lalu jalankan **Run ▶**, atau **Build > Build APK(s)**.

## Cara pakai
- Tempel satu atau banyak link (atau satu teks panjang berisi beberapa URL), lalu **Mulai Unduh**.
- Bisa juga lewat menu **Bagikan** dari aplikasi lain.
- Matikan VPN / Cloudflare WARP saat mengunduh; server pemutar memblokirnya.

## Alur
1. `parseUrlsFromInput` mengekstrak URL unik, lalu diproses berurutan (token `exp` cepat kedaluwarsa).
2. `resolveAnyAdLink`: pola `/e/{id}` memakai jalur HTTP cepat (`/e/` -> `videq_iframe` -> `/ip129jk` -> `playerPath`);
   selain itu atau jika gagal, WebView tersembunyi memblokir pop-up/redirect/iklan, mengklik tombol play, dan mencegat request `.mp4`/`.m3u8`/`stream.php`.
3. `downloadToGallery`: unduh dengan Referer/Cookie yang sesuai ke MediaStore. HLS didukung (varian terbaik); hasil `.ts`, atau `.mp4` untuk fMP4.

## Batasan
- HLS terenkripsi (AES/DRM) belum didukung.
- Unduhan berjalan selama aplikasi terbuka (layar dijaga menyala); belum ada foreground service.
- Gunakan hanya untuk konten yang kamu berhak mengunduhnya.
