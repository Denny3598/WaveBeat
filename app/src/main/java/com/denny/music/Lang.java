package com.denny.music;

import android.content.Context;
import java.util.HashMap;
import java.util.Map;

/**
 * v1.7.6 (Denny): bahasa aplikasi dibanyakin + diterapkan
 * di semua tempat. Kamus pusat: kunci = teks Indonesia
 * asli di kode, nilai = terjemahan [en,ms,jv,su,ko,ja,
 * zh,es,pt,hi,ar]. Ui.text()/text() pemutar/login dan
 * toast() melewati sini, jadi label di Beranda, Jelajahi,
 * Radio, Perpus, Cari, detail, pemutar, popup, update
 * dan pengaturan ikut bahasa terpilih. Teks yang tidak
 * ada di kamus (judul lagu/artis dari server) tampil apa
 * adanya. Pilihan tersimpan di prefs "language" yang sama
 * dengan Pengaturan sejak awal (id/en tetap kompatibel).
 */
public final class Lang {

    private Lang() {}

    public static final String[] CODES = {"id", "en", "ms",
            "jv", "su", "ko", "ja", "zh", "es", "pt",
            "hi", "ar"};
    public static final String[] NAMES = {"Indonesia",
            "English", "Melayu", "Basa Jawa", "Basa Sunda",
            "한국어", "日本語", "中文", "Español",
            "Português", "हिन्दी", "العربية"};

    public static String code(Context ctx) {
        try {
            String c = ctx.getSharedPreferences(
                    SettingsActivity.PREFS, Context.MODE_PRIVATE)
                    .getString("language", "id");
            for (String k : CODES) if (k.equals(c)) return c;
        } catch (Throwable ignored) {}
        return "id";
    }

    public static int indexOf(String code) {
        for (int i = 0; i < CODES.length; i++)
            if (CODES[i].equals(code)) return i;
        return 0;
    }

    private static final Map<String, String[]> D =
            new HashMap<>();
    static {
        put("Beranda", "Home", "Laman utama", "Omah", "Imah", "홈", "ホーム", "首页", "Inicio", "Início", "होम", "الرئيسية");
        put("Jelajahi", "Explore", "Teroka", "Jelajah", "Jelajah", "탐색", "探索", "探索", "Explorar", "Explorar", "खोजें", "استكشاف");
        put("Radio", "Radio", "Radio", "Radio", "Radio", "라디오", "ラジオ", "电台", "Radio", "Rádio", "रेडियो", "الراديو");
        put("Perpus", "Library", "Perpustakaan", "Perpustakaan", "Perpustakaan", "보관함", "ライブラリ", "资料库", "Biblioteca", "Biblioteca", "लाइब्रेरी", "المكتبة");
        put("Perpustakaan", "Library", "Perpustakaan", "Perpustakaan", "Perpustakaan", "보관함", "ライブラリ", "资料库", "Biblioteca", "Biblioteca", "लाइब्रेरी", "المكتبة");
        put("Cari", "Search", "Cari", "Golek", "Pilarian", "검색", "検索", "搜索", "Buscar", "Pesquisar", "खोजें", "بحث");
        put("Putar", "Play", "Main", "Putar", "Putar", "재생", "再生", "播放", "Reproducir", "Reproduzir", "चलाएँ", "تشغيل");
        put("Acak", "Shuffle", "Rawak", "Acak", "Acak", "셔플", "シャッフル", "随机播放", "Aleatorio", "Aleatório", "शफ़ल", "عشوائي");
        put("Ulangi", "Repeat", "Ulang", "Baleni", "Malikan", "반복", "リピート", "重复", "Repetir", "Repetir", "दोहराएँ", "تكرار");
        put("Antrean", "Queue", "Baris gilir", "Antrean", "Antrian", "대기열", "キュー", "队列", "Cola", "Fila", "कतार", "قائمة الانتظار");
        put("Lirik", "Lyrics", "Lirik", "Lirik", "Lirik", "가사", "歌詞", "歌词", "Letras", "Letras", "गीत", "كلمات الأغنية");
        put("Bagikan", "Share", "Kongsi", "Bagikake", "Bagikeun", "공유", "共有", "分享", "Compartir", "Compartilhar", "साझा करें", "مشاركة");
        put("Album", "Album", "Album", "Album", "Album", "앨범", "アルバム", "专辑", "Álbum", "Álbum", "एल्बम", "الألبوم");
        put("Artis", "Artist", "Artis", "Artis", "Artis", "아티스트", "アーティスト", "艺人", "Artista", "Artista", "कलाकार", "الفنان");
        put("Playlist", "Playlist", "Senarai main", "Playlist", "Playlist", "플레이리스트", "プレイリスト", "播放列表", "Lista", "Playlist", "प्लेलिस्ट", "قائمة التشغيل");
        put("Podcast", "Podcast", "Podcast", "Podcast", "Podcast", "팟캐스트", "ポッドキャスト", "播客", "Podcast", "Podcast", "पॉडकास्ट", "بودكاست");
        put("Lagu", "Song", "Lagu", "Lagu", "Lagu", "곡", "曲", "歌曲", "Canción", "Música", "गाना", "أغنية");
        put("Video", "Video", "Video", "Video", "Video", "동영상", "動画", "视频", "Video", "Vídeo", "वीडियो", "فيديو");
        put("Hasil", "Results", "Hasil", "Asil", "Hasil", "결과", "結果", "结果", "Resultados", "Resultados", "परिणाम", "النتائج");
        put("Pilih", "Select", "Pilih", "Pilih", "Pilih", "선택", "選択", "选择", "Elegir", "Selecionar", "चुनें", "اختيار");
        put("Lihat semua", "See all", "Lihat semua", "Deleng kabeh", "Tingali sadayana", "모두 보기", "すべて見る", "查看全部", "Ver todo", "Ver tudo", "सभी देखें", "عرض الكل");
        put("Lihat Semua", "See all", "Lihat Semua", "Deleng kabeh", "Tingali sadayana", "모두 보기", "すべて見る", "查看全部", "Ver todo", "Ver tudo", "सभी देखें", "عرض الكل");
        put("Lihat Album", "View album", "Lihat album", "Deleng album", "Tingali album", "앨범 보기", "アルバムを見る", "查看专辑", "Ver álbum", "Ver álbum", "एल्बम देखें", "عرض الألبوم");
        put("Lihat Artis", "View artist", "Lihat artis", "Deleng artis", "Tingali artis", "아티스트 보기", "アーティストを見る", "查看艺人", "Ver artista", "Ver artista", "कलाकार देखें", "عرض الفنان");
        put("Rilisan terbaru", "Latest release", "Keluaran terkini", "Rilisan paling anyar", "Rilisan panganyarna", "최신 발매", "最新リリース", "最新发行", "Último lanzamiento", "Último lançamento", "नवीनतम रिलीज़", "أحدث إصدار");
        put("Top songs", "Top songs", "Lagu teratas", "Lagu paling dhuwur", "Lagu pangluhurna", "인기곡", "トップソング", "热门歌曲", "Canciones principales", "Músicas principais", "टॉप गाने", "أفضل الأغاني");
        put("Pengaturan", "Settings", "Tetapan", "Setelan", "Setelan", "설정", "設定", "设置", "Ajustes", "Configurações", "सेटिंग्स", "الإعدادات");
        put("Tema gelap", "Dark theme", "Tema gelap", "Tema peteng", "Tema poek", "다크 테마", "ダークテーマ", "深色主题", "Tema oscuro", "Tema escuro", "डार्क थीम", "المظهر الداكن");
        put("Tema terang", "Light theme", "Tema cerah", "Tema padhang", "Tema caang", "라이트 테마", "ライトテーマ", "浅色主题", "Tema claro", "Tema claro", "लाइट थीम", "المظهر الفاتح");
        put("Bahasa aplikasi", "App language", "Bahasa aplikasi", "Basa aplikasi", "Basa aplikasi", "앱 언어", "アプリの言語", "应用语言", "Idioma de la app", "Idioma do app", "ऐप भाषा", "لغة التطبيق");
        put("Masuk dengan Google", "Sign in with Google", "Log masuk dengan Google", "Mlebu nganggo Google", "Asup nganggo Google", "Google로 로그인", "Googleでログイン", "使用 Google 登录", "Iniciar sesión con Google", "Entrar com o Google", "Google से साइन इन करें", "تسجيل الدخول عبر Google");
        put("Masuk ke YouTube Music", "Sign in to YouTube Music", "Log masuk ke YouTube Music", "Mlebu YouTube Music", "Asup YouTube Music", "YouTube Music 로그인", "YouTube Musicにログイン", "登录 YouTube Music", "Iniciar sesión en YouTube Music", "Entrar no YouTube Music", "YouTube Music में साइन इन करें", "تسجيل الدخول إلى YouTube Music");
        put("Keluar dari Akun", "Sign out", "Log keluar", "Metu akun", "Kaluar akun", "로그아웃", "ログアウト", "退出登录", "Cerrar sesión", "Terminar sessão", "साइन आउट", "تسجيل الخروج");
        put("Belum masuk", "Not signed in", "Belum log masuk", "Durung mlebu", "Can asup", "로그인 안 됨", "未ログイン", "未登录", "Sin sesión", "Sem sessão", "साइन इन नहीं", "غير مسجل");
        put("Favorit", "Favourites", "Kegemaran", "Favorit", "Favorit", "즐겨찾기", "お気に入り", "收藏", "Favoritos", "Favoritos", "पसंदीदा", "المفضلة");
        put("Tambah ke Favorit", "Add to favourites", "Tambah ke kegemaran", "Tambah favorit", "Tambah favorit", "즐겨찾기 추가", "お気に入りに追加", "添加到收藏", "Añadir a favoritos", "Adicionar aos favoritos", "पसंदीदा में जोड़ें", "إضافة إلى المفضلة");
        put("Hapus dari Favorit", "Remove from favourites", "Buang dari kegemaran", "Busak favorit", "Hapus favorit", "즐겨찾기 제거", "お気に入りから削除", "从收藏中删除", "Quitar de favoritos", "Remover dos favoritos", "पसंदीदा से हटाएँ", "إزالة من المفضلة");
        put("Ditambah ke favorit", "Added to favourites", "Ditambah ke kegemaran", "Ditambah favorit", "Ditambah favorit", "즐겨찾기에 추가됨", "お気に入りに追加しました", "已添加到收藏", "Añadido a favoritos", "Adicionado aos favoritos", "पसंदीदा में जोड़ा गया", "تمت الإضافة إلى المفضلة");
        put("Dihapus dari favorit", "Removed from favourites", "Dibuang dari kegemaran", "Dibusak favorit", "Dihapus favorit", "즐겨찾기에서 제거됨", "お気に入りから削除しました", "已从收藏中删除", "Quitado de favoritos", "Removido dos favoritos", "पसंदीदा से हटाया गया", "تمت الإزالة من المفضلة");
        put("Tambah ke antrean", "Add to queue", "Tambah ke baris gilir", "Tambah antrean", "Tambah antrian", "대기열에 추가", "キューに追加", "添加到队列", "Añadir a la cola", "Adicionar à fila", "कतार में जोड़ें", "إضافة إلى قائمة الانتظار");
        put("Ditambah ke antrean", "Added to queue", "Ditambah ke baris gilir", "Ditambah antrean", "Ditambah antrian", "대기열에 추가됨", "キューに追加しました", "已添加到队列", "Añadido a la cola", "Adicionado à fila", "कतार में जोड़ा गया", "تمت الإضافة إلى القائمة");
        put("Putar berikutnya", "Play next", "Main seterusnya", "Putar sabanjure", "Putar salajengna", "다음에 재생", "次に再生", "下一首播放", "Reproducir siguiente", "Reproduzir a seguir", "अगला चलाएँ", "التشغيل التالي");
        put("Diputar berikutnya", "Playing next", "Dimainkan seterusnya", "Diputer sabanjure", "Diputer salajengna", "다음에 재생됩니다", "次に再生します", "即将播放", "Se reproducirá siguiente", "Será reproduzido a seguir", "अगला चलेगा", "سيتم تشغيله تاليًا");
        put("Tambah ke playlist", "Add to playlist", "Tambah ke senarai main", "Tambah playlist", "Tambah playlist", "플레이리스트에 추가", "プレイリストに追加", "添加到播放列表", "Añadir a la lista", "Adicionar à playlist", "प्लेलिस्ट में जोड़ें", "إضافة إلى قائمة التشغيل");
        put("Unduh untuk offline", "Download for offline", "Muat turun untuk luar talian", "Undhuh offline", "Unduh offline", "오프라인 다운로드", "オフライン用にダウンロード", "下载以便离线收听", "Descargar sin conexión", "Baixar para offline", "ऑफ़लाइन के लिए डाउनलोड", "التنزيل دون اتصال");
        put("Hapus unduhan", "Delete download", "Padam muat turun", "Busak undhuhan", "Hapus unduhan", "다운로드 삭제", "ダウンロードを削除", "删除下载", "Eliminar descarga", "Excluir download", "डाउनलोड हटाएँ", "حذف التنزيل");
        put("Unduhan dihapus", "Download deleted", "Muat turun dipadam", "Undhuhan dibusak", "Unduhan dihapus", "다운로드 삭제됨", "ダウンロードを削除しました", "下载已删除", "Descarga eliminada", "Download excluído", "डाउनलोड हटाया गया", "تم حذف التنزيل");
        put("Timer tidur", "Sleep timer", "Pemasa tidur", "Timer turu", "Timer sare", "수면 타이머", "スリープタイマー", "睡眠定时器", "Temporizador de apagado", "Temporizador", "स्लीप टाइमर", "مؤقت النوم");
        put("Mati", "Off", "Mati", "Mati", "Pareum", "끔", "オフ", "关", "Desactivado", "Desativado", "बंद", "إيقاف");
        put("Sumber lirik", "Lyrics source", "Sumber lirik", "Sumber lirik", "Sumber lirik", "가사 출처", "歌詞のソース", "歌词来源", "Fuente de letras", "Fonte das letras", "गीत स्रोत", "مصدر كلمات الأغنية");
        put("Audio output", "Audio output", "Output audio", "Output audio", "Output audio", "오디오 출력", "オーディオ出力", "音频输出", "Salida de audio", "Saída de áudio", "ऑडियो आउटपुट", "إخراج الصوت");
        put("Output audio", "Audio output", "Output audio", "Output audio", "Output audio", "오디오 출력", "オーディオ出力", "音频输出", "Salida de audio", "Saída de áudio", "ऑडियो आउटपुट", "إخراج الصوت");
        put("Speaker HP", "Phone speaker", "Pembesar suara telefon", "Speaker HP", "Speaker HP", "휴대폰 스피커", "スマホのスピーカー", "手机扬声器", "Altavoz del teléfono", "Alto-falante do celular", "फ़ोन स्पीकर", "مكبر صوت الهاتف");
        put("Headset kabel", "Wired headset", "Set kepala berwayar", "Headset kabel", "Headset kabel", "유선 헤드셋", "有線ヘッドセット", "有线耳机", "Auriculares con cable", "Fone com fio", "वायर्ड हेडसेट", "سماعة سلكية");
        put("Memuat…", "Loading…", "Memuatkan…", "Ngemot…", "Ngamuat…", "로딩 중…", "読み込み中…", "加载中…", "Cargando…", "Carregando…", "लोड हो रहा है…", "جارٍ التحميل…");
        put("Coba lagi", "Try again", "Cuba lagi", "Coba maneh", "Coba deui", "다시 시도", "再試行", "重试", "Reintentar", "Tentar de novo", "फिर कोशिश करें", "حاول مرة أخرى");
        put("Tidak ada isi.", "Nothing here.", "Tiada isi.", "Ora ana isi.", "Teu aya eusi.", "내용이 없습니다.", "内容がありません。", "暂无内容。", "No hay nada.", "Nada aqui.", "यहाँ कुछ नहीं है।", "لا يوجد شيء هنا.");
        put("Riwayat", "History", "Sejarah", "Riwayat", "Riwayat", "기록", "履歴", "历史记录", "Historial", "Histórico", "इतिहास", "السجل");
        put("Pencarian terbaru", "Recent searches", "Carian terkini", "Panggolekan anyar", "Pilarian panganyarna", "최근 검색", "最近の検索", "最近搜索", "Búsquedas recientes", "Pesquisas recentes", "हाल की खोजें", "عمليات البحث الأخيرة");
        put("Pencarian", "Search", "Carian", "Panggolekan", "Pilarian", "검색", "検索", "搜索", "Búsqueda", "Pesquisa", "खोज", "بحث");
        put("Yang baru", "What's new", "Apa yang baru", "Sing anyar", "Nu anyar", "새로운 소식", "新着情報", "新功能", "Novedades", "Novidades", "क्या नया है", "ما الجديد");
        put("Nanti saja", "Later", "Nanti sahaja", "Mengko wae", "Engke wae", "나중에", "後で", "稍后", "Más tarde", "Depois", "बाद में", "لاحقًا");
        put("Update sekarang", "Update now", "Kemas kini sekarang", "Update saiki", "Update ayeuna", "지금 업데이트", "今すぐ更新", "立即更新", "Actualizar ahora", "Atualizar agora", "अभी अपडेट करें", "التحديث الآن");
        put("Oke", "OK", "OK", "Oke", "Oké", "확인", "OK", "确定", "Aceptar", "OK", "ठीक है", "حسنًا");
        put("Hapus", "Delete", "Padam", "Busak", "Hapus", "삭제", "削除", "删除", "Eliminar", "Excluir", "हटाएँ", "حذف");
        put("Tutup", "Close", "Tutup", "Tutup", "Tutup", "닫기", "閉じる", "关闭", "Cerrar", "Fechar", "बंद करें", "إغلاق");
        put("Salin kode", "Copy code", "Salin kod", "Salin kode", "Salin kode", "코드 복사", "コードをコピー", "复制代码", "Copiar código", "Copiar código", "कोड कॉपी करें", "نسخ الرمز");
        put("Kode disalin", "Code copied", "Kod disalin", "Kode disalin", "Kode disalin", "코드가 복사됨", "コードをコピーしました", "代码已复制", "Código copiado", "Código copiado", "कोड कॉपी हो गया", "تم نسخ الرمز");
        put("Disimpan di HP ini", "Saved on this phone", "Disimpan di telefon ini", "Disimpen ing HP iki", "Disimpen di HP ieu", "이 휴대폰에 저장됨", "このスマホに保存しました", "已保存在此手机", "Guardado en este teléfono", "Salvo neste celular", "इस फ़ोन में सहेजा गया", "تم الحفظ على هذا الهاتف");
        put("Urutan asli", "Original order", "Susunan asal", "Urutan asli", "Urutan aslina", "원래 순서", "元の順序", "原始顺序", "Orden original", "Ordem original", "मूल क्रम", "الترتيب الأصلي");
        put("Urutan semula", "Original order", "Susunan asal", "Urutan asli", "Urutan aslina", "원래 순서", "元の順序", "原始顺序", "Orden original", "Ordem original", "मूल क्रम", "الترتيب الأصلي");
        put("Durasi terpendek", "Shortest first", "Paling pendek dahulu", "Paling cendhak dhisik", "Pangpondokna heula", "짧은 순", "短い順", "时长最短", "Más cortas primero", "Mais curtas primeiro", "सबसे छोटी पहले", "الأقصر أولًا");
        put("Durasi terpanjang", "Longest first", "Paling panjang dahulu", "Paling dawa dhisik", "Pangpanjangna heula", "긴 순", "長い順", "时长最长", "Más largas primero", "Mais longas primeiro", "सबसे लंबी पहले", "الأطول أولًا");
        put("Acak aktif", "Shuffle on", "Rawak aktif", "Acak aktif", "Acak aktif", "셔플 켜짐", "シャッフル オン", "随机播放已开", "Aleatorio activado", "Aleatório ativado", "शफ़ल चालू", "العشوائي مفعّل");
        put("Acak mati", "Shuffle off", "Rawak mati", "Acak mati", "Acak pareum", "셔플 꺼짐", "シャッフル オフ", "随机播放已关", "Aleatorio desactivado", "Aleatório desativado", "शफ़ल बंद", "العشوائي متوقف");
        put("Ulangi semua", "Repeat all", "Ulang semua", "Baleni kabeh", "Malikan sadayana", "전체 반복", "全曲リピート", "全部重复", "Repetir todo", "Repetir tudo", "सभी दोहराएँ", "تكرار الكل");
        put("Ulangi lagu ini", "Repeat this song", "Ulang lagu ini", "Baleni lagu iki", "Malikan lagu ieu", "이 곡 반복", "この曲をリピート", "单曲循环", "Repetir esta canción", "Repetir esta música", "यह गाना दोहराएँ", "تكرار هذه الأغنية");
        put("Ulangi mati", "Repeat off", "Ulang mati", "Baleni mati", "Malikan pareum", "반복 꺼짐", "リピート オフ", "重复已关", "Repetición desactivada", "Repetição desativada", "दोहराव बंद", "التكرار متوقف");
        put("Sumber", "Source", "Sumber", "Sumber", "Sumber", "출처", "ソース", "来源", "Fuente", "Fonte", "स्रोत", "المصدر");
        put("Lebih sedikit", "Show less", "Tunjuk kurang", "Luwih sithik", "Leuwih saeutik", "간략히", "折りたたむ", "收起", "Mostrar menos", "Mostrar menos", "कम दिखाएँ", "عرض أقل");
        put("Bagikan tidak tersedia", "Sharing unavailable", "Perkongsian tidak tersedia", "Bagikake ora kasedhiya", "Bagikeun teu sayogi", "공유할 수 없음", "共有できません", "无法分享", "Compartir no disponible", "Compartilhamento indisponível", "साझा उपलब्ध नहीं", "المشاركة غير متاحة");
        put("Menu lagu tidak tersedia", "Song menu unavailable", "Menu lagu tidak tersedia", "Menu lagu ora kasedhiya", "Menu lagu teu sayogi", "곡 메뉴를 사용할 수 없음", "曲メニューは利用できません", "歌曲菜单不可用", "Menú no disponible", "Menu indisponível", "गाना मेनू उपलब्ध नहीं", "قائمة الأغنية غير متاحة");
        put("Halaman artis tidak ditemukan", "Artist page not found", "Halaman artis tidak ditemui", "Halaman artis ora ketemu", "Halaman artis teu kapanggih", "아티스트 페이지를 찾을 수 없음", "アーティストページが見つかりません", "未找到艺人页面", "Página del artista no encontrada", "Página do artista não encontrada", "कलाकार पृष्ठ नहीं मिला", "صفحة الفنان غير موجودة");
        put("Halaman album tidak ditemukan", "Album page not found", "Halaman album tidak ditemui", "Halaman album ora ketemu", "Halaman album teu kapanggih", "앨범 페이지를 찾을 수 없음", "アルバムページが見つかりません", "未找到专辑页面", "Página del álbum no encontrada", "Página do álbum não encontrada", "एल्बम पृष्ठ नहीं मिला", "صفحة الألبوم غير موجودة");
        put("Lagu gagal diputar", "Song failed to play", "Lagu gagal dimainkan", "Lagu gagal diputer", "Lagu gagal diputer", "곡 재생 실패", "曲を再生できませんでした", "歌曲播放失败", "No se pudo reproducir", "Não foi possível reproduzir", "गाना नहीं चला", "فشل تشغيل الأغنية");
        put("Tidak ada lagu yang bisa diputar", "No playable songs", "Tiada lagu boleh dimainkan", "Ora ana lagu sing bisa diputer", "Teu aya lagu nu bisa diputer", "재생할 곡이 없음", "再生できる曲がありません", "没有可播放的歌曲", "No hay canciones", "Nenhuma música tocável", "कोई गाना नहीं चल सकता", "لا توجد أغانٍ قابلة للتشغيل");
        put("Sudah keluar dari akun", "Signed out", "Sudah log keluar", "Wis metu akun", "Geus kaluar akun", "로그아웃됨", "ログアウトしました", "已退出登录", "Sesión cerrada", "Sessão encerrada", "साइन आउट हो गया", "تم تسجيل الخروج");
        put("Berhasil masuk ke YouTube Music", "Signed in to YouTube Music", "Berjaya log masuk ke YouTube Music", "Kasil mlebu YouTube Music", "Hasil asup YouTube Music", "YouTube Music에 로그인됨", "YouTube Musicにログインしました", "已登录 YouTube Music", "Sesión iniciada en YouTube Music", "Sessão iniciada no YouTube Music", "YouTube Music में साइन इन हो गया", "تم تسجيل الدخول إلى YouTube Music");
    }

    private static void put(String id, String... tr) {
        D.put(id, tr);
    }

    /** Terjemahkan teks UI Indonesia ke bahasa terpilih. */
    public static String t(Context ctx, String s) {
        if (s == null || s.isEmpty() || ctx == null) return s;
        String code = code(ctx);
        if ("id".equals(code)) return s;
        int i = indexOf(code) - 1;
        String[] tr = D.get(s);
        if (tr != null && i >= 0 && i < tr.length) return tr[i];
        // Awalan gabungan yang sering muncul di UI.
        String[][] pre = {{"Lagu \u2022 ", "Lagu", " \u2022 "},
                {"Album \u2022 ", "Album", " \u2022 "},
                {"Lirik oleh ", "Lirik", ": "}};
        for (String[] pr : pre) {
            if (s.startsWith(pr[0])) {
                String[] base = D.get(pr[1]);
                if (base != null && i >= 0 && i < base.length)
                    return base[i] + pr[2]
                            + s.substring(pr[0].length());
            }
        }
        return s;
    }
}
