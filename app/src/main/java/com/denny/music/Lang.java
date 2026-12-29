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
        put("Cover bergerak", "Animated cover", "Sampul bergerak", "Cover obah", "Cover gerak", "움직이는 커버", "動くカバー", "动态封面", "Portada animada", "Capa animada", "चलता कवर", "غلاف متحرك");
        put("Cover album bergerak di pemutar", "Moving album cover in the player", "Sampul album bergerak dalam pemain", "Cover album obah ing pemutar", "Cover album gerak di pamaen", "플레이어에서 움직이는 앨범 커버", "プレーヤーで動くアルバムカバー", "播放器中的动态专辑封面", "Portada del álbum en movimiento", "Capa do álbum em movimento", "प्लेयर में चलता एल्बम कवर", "غلاف الألبوم المتحرك في المشغّل");
        put("Tab awal", "Start tab", "Tab permulaan", "Tab wiwitan", "Tab awal", "시작 탭", "開始タブ", "起始标签", "Pestaña inicial", "Aba inicial", "शुरुआती टैब", "علامة البداية");
        put("Tab saat aplikasi dibuka", "Tab shown when the app opens", "Tab apabila aplikasi dibuka", "Tab nalika aplikasi dibukak", "Tab nalika aplikasi dibuka", "앱을 열 때 표시되는 탭", "アプリを開いたときのタブ", "打开应用时显示的标签", "Pestaña al abrir la app", "Aba ao abrir o app", "ऐप खुलने पर टैब", "علامة عند فتح التطبيق");
        put("Kurangi animasi", "Reduce animations", "Kurangkan animasi", "Kurangi animasi", "Kurangi animasi", "애니메이션 줄이기", "アニメーションを減らす", "减少动画", "Reducir animaciones", "Reduzir animações", "एनिमेशन कम करें", "تقليل الرسوم المتحركة");
        put("Animasi lebih ringan untuk HP berat", "Lighter animations for slower phones", "Animasi lebih ringan untuk telefon perlahan", "Animasi luwih entheng kanggo HP abot", "Animasi leuwih hampang keur HP beurat", "느린 휴대폰용 가벼운 애니메이션", "重いスマホ向けの軽いアニメーション", "为较慢手机减轻动画", "Animaciones más ligeras", "Animações mais leves", "धीमे फ़ोन के लिए हल्का एनिमेशन", "رسوم أخف للهواتف البطيئة");
        put("BAHASA", "LANGUAGE", "BAHASA", "BASA", "BASA", "언어", "言語", "语言", "IDIOMA", "IDIOMA", "भाषा", "اللغة");
        put("Bahasa tampilan WaveBeat", "WaveBeat display language", "Bahasa paparan WaveBeat", "Basa tampilan WaveBeat", "Basa tampilan WaveBeat", "WaveBeat 표시 언어", "WaveBeatの表示言語", "WaveBeat 显示语言", "Idioma de WaveBeat", "Idioma do WaveBeat", "WaveBeat प्रदर्शन भाषा", "لغة عرض WaveBeat");
        put("Bahasa konten", "Content language", "Bahasa kandungan", "Basa konten", "Basa eusi", "콘텐츠 언어", "コンテンツの言語", "内容语言", "Idioma del contenido", "Idioma do conteúdo", "सामग्री भाषा", "لغة المحتوى");
        put("Bahasa isi YouTube Music", "YouTube Music content language", "Bahasa kandungan YouTube Music", "Basa isi YouTube Music", "Basa eusi YouTube Music", "YouTube Music 콘텐츠 언어", "YouTube Musicのコンテンツ言語", "YouTube Music 内容语言", "Idioma de YouTube Music", "Idioma do YouTube Music", "YouTube Music सामग्री भाषा", "لغة محتوى YouTube Music");
        put("Wilayah konten", "Content region", "Wilayah kandungan", "Wilayah konten", "Wilayah eusi", "콘텐츠 지역", "コンテンツの地域", "内容地区", "Región del contenido", "Região do conteúdo", "सामग्री क्षेत्र", "منطقة المحتوى");
        put("Negara isi YouTube Music", "YouTube Music content country", "Negara kandungan YouTube Music", "Negara isi YouTube Music", "Nagara eusi YouTube Music", "YouTube Music 콘텐츠 국가", "YouTube Musicの国", "YouTube Music 内容国家", "País de YouTube Music", "País do YouTube Music", "YouTube Music देश", "بلد محتوى YouTube Music");
        put("Romanisasi lirik", "Lyrics romanisation", "Romanisasi lirik", "Romanisasi lirik", "Romanisasi lirik", "가사 로마자 표기", "歌詞のローマ字", "歌词罗马音", "Romanización de letras", "Romanização das letras", "गीत रोमनकरण", "رومنة كلمات الأغنية");
        put("Tulisan Latin di bawah lirik", "Latin text under the lyrics", "Teks Latin di bawah lirik", "Tulisan Latin ing ngisor lirik", "Tulisan Latin di handap lirik", "가사 아래 로마자", "歌詞の下のローマ字", "歌词下方的拉丁文字", "Texto latino bajo la letra", "Texto latino sob a letra", "गीत के नीचे लैटिन पाठ", "نص لاتيني أسفل الكلمات");
        put("Ikuti bahasa aplikasi", "Follow app language", "Ikut bahasa aplikasi", "Melu basa aplikasi", "Nuturkeun basa aplikasi", "앱 언어 따르기", "アプリの言語に従う", "跟随应用语言", "Seguir idioma de la app", "Seguir idioma do app", "ऐप भाषा का पालन करें", "اتباع لغة التطبيق");
        put("Otomatis dari lokasi", "Automatic from location", "Automatik dari lokasi", "Otomatis saka lokasi", "Otomatis tina lokasi", "위치에서 자동", "位置から自動", "根据位置自动", "Automático según ubicación", "Automático pela localização", "स्थान से स्वचालित", "تلقائي من الموقع");
        put("Otomatis", "Automatic", "Automatik", "Otomatis", "Otomatis", "자동", "自動", "自动", "Automático", "Automático", "स्वचालित", "تلقائي");
        put("Selalu tampil", "Always show", "Sentiasa tunjuk", "Tansah tampil", "Salawasna tampil", "항상 표시", "常に表示", "始终显示", "Mostrar siempre", "Mostrar sempre", "हमेशा दिखाएँ", "إظهار دائمًا");
        put("Sembunyikan", "Hide", "Sembunyikan", "Delikake", "Sumputkeun", "숨기기", "隠す", "隐藏", "Ocultar", "Ocultar", "छिपाएँ", "إخفاء");
        put("Kualitas streaming lagu", "Song streaming quality", "Kualiti penstriman lagu", "Kualitas streaming lagu", "Kualitas streaming lagu", "곡 스트리밍 품질", "曲のストリーミング品質", "歌曲流媒体质量", "Calidad de streaming", "Qualidade de streaming", "गाना स्ट्रीमिंग गुणवत्ता", "جودة بث الأغنية");
        put("Timer tidur bawaan", "Default sleep timer", "Pemasa tidur lalai", "Timer turu bawaan", "Timer sare bawaan", "기본 수면 타이머", "既定のスリープタイマー", "默认睡眠定时器", "Temporizador predeterminado", "Temporizador padrão", "डिफ़ॉल्ट स्लीप टाइमर", "مؤقت النوم الافتراضي");
        put("Otomatis saat mulai memutar", "Applied automatically when playback starts", "Automatik apabila mula bermain", "Otomatis nalika wiwit muter", "Otomatis nalika mimiti muter", "재생 시작 시 자동 적용", "再生開始時に自動適用", "开始播放时自动应用", "Al empezar a reproducir", "Ao começar a tocar", "चलना शुरू होने पर स्वतः", "عند بدء التشغيل تلقائيًا");
        put("menit", "minutes", "minit", "menit", "menit", "분", "分", "分钟", "minutos", "minutos", "मिनट", "دقائق");
        put("Kualitas unduhan", "Download quality", "Kualiti muat turun", "Kualitas undhuhan", "Kualitas unduhan", "다운로드 품질", "ダウンロード品質", "下载质量", "Calidad de descarga", "Qualidade de download", "डाउनलोड गुणवत्ता", "جودة التنزيل");
        put("Kualitas lagu yang diunduh", "Quality of downloaded songs", "Kualiti lagu yang dimuat turun", "Kualitas lagu sing diundhuh", "Kualitas lagu anu diunduh", "다운로드한 곡 품질", "ダウンロード曲の品質", "下载歌曲质量", "Calidad de descargas", "Qualidade dos downloads", "डाउनलोड गानों की गुणवत्ता", "جودة الأغاني المنزلة");
        put("Unduh hanya lewat Wi-Fi", "Download only on Wi-Fi", "Muat turun hanya melalui Wi-Fi", "Undhuh mung liwat Wi-Fi", "Unduh ngan lewat Wi-Fi", "Wi-Fi에서만 다운로드", "Wi-Fiでのみダウンロード", "仅通过 Wi-Fi 下载", "Descargar solo con Wi-Fi", "Baixar só no Wi-Fi", "केवल Wi-Fi पर डाउनलोड", "التنزيل عبر Wi-Fi فقط");
        put("Hemat kuota data seluler", "Save mobile data", "Jimat data mudah alih", "Ngirit kuota data seluler", "Hemat kuota data seluler", "모바일 데이터 절약", "モバイルデータを節約", "节省移动数据", "Ahorrar datos móviles", "Economizar dados móveis", "मोबाइल डेटा बचाएँ", "توفير بيانات الجوال");
        put("Putar full", "Full playback", "Main penuh", "Putar full", "Putar full", "전체 재생", "フル再生", "完整播放", "Reproducción completa", "Reprodução completa", "पूरा प्लेबैक", "التشغيل الكامل");
        put("Login kode sudah aktif", "Code sign-in is active", "Log masuk kod aktif", "Login kode wis aktif", "Login kode geus aktif", "코드 로그인 활성화됨", "コードログイン有効", "代码登录已启用", "Inicio con código activo", "Login por código ativo", "कोड लॉगिन सक्रिय है", "تسجيل الدخول بالرمز مفعّل");
        put("Aktifkan sekali pakai kode", "Activate once with a code", "Aktifkan sekali dengan kod", "Aktifake sepisan nganggo kode", "Aktifkeun sakali make kode", "코드로 한 번 활성화", "コードで一度有効化", "用代码激活一次", "Activar una vez con código", "Ativar uma vez com código", "कोड से एक बार सक्रिय करें", "التفعيل مرة واحدة برمز");
        put("Aktif", "Active", "Aktif", "Aktif", "Aktif", "활성", "有効", "已启用", "Activo", "Ativo", "सक्रिय", "مفعّل");
        put("Putar full sudah aktif", "Full playback is already active", "Main penuh sudah aktif", "Putar full wis aktif", "Putar full geus aktif", "전체 재생이 이미 활성화됨", "フル再生は有効です", "完整播放已启用", "La reproducción completa está activa", "A reprodução completa está ativa", "पूरा प्लेबैक सक्रिय है", "التشغيل الكامل مفعّل");
        put("Kebijakan privasi", "Privacy policy", "Dasar privasi", "Kebijakan privasi", "Kawijakan privasi", "개인정보 처리방침", "プライバシーポリシー", "隐私政策", "Política de privacidad", "Política de privacidade", "गोपनीयता नीति", "سياسة الخصوصية");
        put("Data yang dipakai WaveBeat", "Data WaveBeat uses", "Data yang digunakan WaveBeat", "Data sing dienggo WaveBeat", "Data anu dipake WaveBeat", "WaveBeat가 사용하는 데이터", "WaveBeatが使うデータ", "WaveBeat 使用的数据", "Datos que usa WaveBeat", "Dados que o WaveBeat usa", "WaveBeat द्वारा उपयोग डेटा", "البيانات التي يستخدمها WaveBeat");
        put("Lisensi sumber terbuka", "Open-source licences", "Lesen sumber terbuka", "Lisensi sumber terbuka", "Lisensi sumber kabuka", "오픈소스 라이선스", "オープンソースライセンス", "开源许可", "Licencias de código abierto", "Licenças de código aberto", "ओपन-सोर्स लाइसेंस", "تراخيص المصدر المفتوح");
        put("Font dan layanan yang dipakai", "Fonts and services used", "Fon dan perkhidmatan digunakan", "Font lan layanan sing dienggo", "Font jeung layanan anu dipake", "사용된 글꼴과 서비스", "使用フォントとサービス", "使用的字体和服务", "Fuentes y servicios", "Fontes e serviços", "उपयोग किए फ़ॉन्ट और सेवाएँ", "الخطوط والخدمات المستخدمة");
        put("Bagikan WaveBeat", "Share WaveBeat", "Kongsi WaveBeat", "Bagikake WaveBeat", "Bagikeun WaveBeat", "WaveBeat 공유", "WaveBeatを共有", "分享 WaveBeat", "Compartir WaveBeat", "Compartilhar WaveBeat", "WaveBeat साझा करें", "مشاركة WaveBeat");
        put("Kirim tautan unduhan ke teman", "Send the download link to friends", "Hantar pautan muat turun kepada rakan", "Kirim tautan undhuhan marang kanca", "Kirim tautan unduhan ka babaturan", "다운로드 링크를 친구에게 보내기", "ダウンロードリンクを友達へ", "把下载链接发给朋友", "Enviar enlace a amigos", "Enviar link aos amigos", "दोस्तों को डाउनलोड लिंक भेजें", "إرسال رابط التنزيل للأصدقاء");
        put("Cadangkan & pulihkan pengaturan", "Back up & restore settings", "Sandarkan & pulihkan tetapan", "Cadangake & pulihake setelan", "Cadangkeun & pulihkeun setelan", "설정 백업 및 복원", "設定のバックアップと復元", "备份与恢复设置", "Copia y restauración", "Backup e restauração", "सेटिंग बैकअप व पुनर्स्थापना", "نسخ الإعدادات واستعادتها");
        put("Simpan atau muat file pengaturan", "Save or load a settings file", "Simpan atau muat fail tetapan", "Simpen utawa muat file setelan", "Simpen atawa muat file setelan", "설정 파일 저장 또는 불러오기", "設定ファイルの保存・読込", "保存或加载设置文件", "Guardar o cargar ajustes", "Salvar ou carregar ajustes", "सेटिंग फ़ाइल सहेजें या लोड करें", "حفظ أو تحميل ملف الإعدادات");
        put("Cadangkan pengaturan", "Back up settings", "Sandarkan tetapan", "Cadangake setelan", "Cadangkeun setelan", "설정 백업", "設定をバックアップ", "备份设置", "Guardar ajustes", "Fazer backup", "सेटिंग बैकअप", "نسخ الإعدادات");
        put("Pulihkan pengaturan", "Restore settings", "Pulihkan tetapan", "Pulihake setelan", "Pulihkeun setelan", "설정 복원", "設定を復元", "恢复设置", "Restaurar ajustes", "Restaurar ajustes", "सेटिंग पुनर्स्थापित करें", "استعادة الإعدادات");
        put("DIAGNOSTIK", "DIAGNOSTICS", "DIAGNOSTIK", "DIAGNOSTIK", "DIAGNOSTIK", "진단", "診断", "诊断", "DIAGNÓSTICO", "DIAGNÓSTICO", "निदान", "التشخيص");
        put("Diagnostik pemutaran lagu", "Song playback diagnostics", "Diagnostik main lagu", "Diagnostik putar lagu", "Diagnostik muter lagu", "곡 재생 진단", "曲再生の診断", "歌曲播放诊断", "Diagnóstico de reproducción", "Diagnóstico de reprodução", "गाना प्लेबैक निदान", "تشخيص تشغيل الأغنية");
        put("Catatan putar terakhir", "Last playback log", "Log main terakhir", "Cathetan putar pungkasan", "Catetan muter pamungkas", "마지막 재생 기록", "最後の再生ログ", "上次播放日志", "Registro de reproducción", "Registro de reprodução", "अंतिम प्लेबैक लॉग", "سجل التشغيل الأخير");
        put("Diagnostik lirik", "Lyrics diagnostics", "Diagnostik lirik", "Diagnostik lirik", "Diagnostik lirik", "가사 진단", "歌詞の診断", "歌词诊断", "Diagnóstico de letras", "Diagnóstico de letras", "गीत निदान", "تشخيص كلمات الأغنية");
        put("Hasil layanan lirik lagu terakhir", "Last song lyric service results", "Keputusan perkhidmatan lirik lagu terakhir", "Asil layanan lirik lagu pungkasan", "Hasil layanan lirik lagu pamungkas", "마지막 곡 가사 서비스 결과", "最後の曲の歌詞サービス結果", "上一首歌词服务结果", "Resultados de letras", "Resultados de letras", "अंतिम गाने के गीत सेवा परिणाम", "نتائج خدمة كلمات آخر أغنية");
        put("Diagnostik aplikasi", "App diagnostics", "Diagnostik aplikasi", "Diagnostik aplikasi", "Diagnostik aplikasi", "앱 진단", "アプリ診断", "应用诊断", "Diagnóstico de la app", "Diagnóstico do app", "ऐप निदान", "تشخيص التطبيق");
        put("Catatan crash terakhir dan penyebabnya", "Last crash log and its cause", "Log ranap terakhir dan puncanya", "Cathetan crash pungkasan lan sebabe", "Catetan crash pamungkas jeung sababna", "마지막 충돌 기록과 원인", "最後のクラッシュと原因", "上次崩溃日志及原因", "Último fallo y su causa", "Última falha e causa", "अंतिम क्रैश लॉग और कारण", "سجل آخر عطل وسببه");
        put("Salin laporan diagnostik", "Copy diagnostics report", "Salin laporan diagnostik", "Salin laporan diagnostik", "Salin laporan diagnostik", "진단 보고서 복사", "診断レポートをコピー", "复制诊断报告", "Copiar informe", "Copiar relatório", "निदान रिपोर्ट कॉपी करें", "نسخ تقرير التشخيص");
        put("Satu teks untuk dikirim ke pengembang", "One text to send to the developer", "Satu teks untuk dihantar kepada pembangun", "Siji teks kanggo dikirim menyang pengembang", "Hiji teks keur dikirim ka pangembang", "개발자에게 보낼 텍스트", "開発者へ送るテキスト", "发送给开发者的一段文本", "Un texto para el desarrollador", "Um texto para o desenvolvedor", "डेवलपर को भेजने हेतु पाठ", "نص واحد للمطور");
        put("Belum ada lagu yang liriknya dimuat.", "No song lyrics have loaded yet.", "Belum ada lirik lagu dimuatkan.", "Durung ana lagu sing lirike dimuat.", "Can aya lagu anu lirikna dimuat.", "아직 불러온 가사가 없습니다.", "まだ歌詞は読み込まれていません。", "尚未加载任何歌词。", "Aún no hay letras cargadas.", "Nenhuma letra carregada ainda.", "अभी कोई गीत लोड नहीं हुआ।", "لم تُحمّل كلمات بعد.");
        put("berhasil (sinkron)", "succeeded (synced)", "berjaya (segerak)", "kasil (sinkron)", "hasil (sinkron)", "성공 (동기화)", "成功（同期）", "成功（同步）", "correcto (sincronizado)", "sucesso (sincronizado)", "सफल (सिंक)", "نجح (متزامن)");
        put("berhasil (teks biasa)", "succeeded (plain text)", "berjaya (teks biasa)", "kasil (teks biasa)", "hasil (teks biasa)", "성공 (일반 텍스트)", "成功（テキスト）", "成功（纯文本）", "correcto (texto)", "sucesso (texto)", "सफल (सादा पाठ)", "نجح (نص عادي)");
        put("gagal dimuat (jaringan/server)", "failed to load (network/server)", "gagal dimuatkan (rangkaian/pelayan)", "gagal dimuat (jaringan/server)", "gagal dimuat (jaringan/server)", "불러오기 실패 (네트워크/서버)", "読込失敗（ネットワーク/サーバー）", "加载失败（网络/服务器）", "error de carga (red/servidor)", "falha ao carregar (rede/servidor)", "लोड विफल (नेटवर्क/सर्वर)", "فشل التحميل (شبكة/خادم)");
        put("tidak ada liriknya", "no lyrics", "tiada lirik", "ora ana lirike", "teu aya lirikna", "가사 없음", "歌詞なし", "没有歌词", "sin letras", "sem letras", "गीत नहीं", "لا كلمات");
        put("belum ditanya", "not asked yet", "belum ditanya", "durung ditakoni", "can ditanya", "아직 묻지 않음", "未照会", "尚未询问", "aún no consultado", "ainda não consultado", "अभी नहीं पूछा", "لم يُسأل بعد");
        put("Dipakai: ", "Used: ", "Digunakan: ", "Dienggo: ", "Dipake: ", "사용: ", "使用: ", "使用：", "Usado: ", "Usado: ", "उपयोग: ", "المستخدم: ");
        put("tidak ada", "none", "tiada", "ora ana", "teu aya", "없음", "なし", "无", "ninguno", "nenhum", "कोई नहीं", "لا شيء");
        put("Perangkat", "Device", "Peranti", "Perangkat", "Perangkat", "기기", "デバイス", "设备", "Dispositivo", "Dispositivo", "डिवाइस", "الجهاز");
        put("Laporan diagnostik disalin", "Diagnostics report copied", "Laporan diagnostik disalin", "Laporan diagnostik disalin", "Laporan diagnostik disalin", "진단 보고서 복사됨", "診断レポートをコピーしました", "诊断报告已复制", "Informe copiado", "Relatório copiado", "निदान रिपोर्ट कॉपी हुई", "تم نسخ تقرير التشخيص");
        put("Salin gagal", "Copy failed", "Salin gagal", "Salin gagal", "Salin gagal", "복사 실패", "コピー失敗", "复制失败", "Error al copiar", "Falha ao copiar", "कॉपी विफल", "فشل النسخ");
        put("Pengaturan dicadangkan", "Settings backed up", "Tetapan disandarkan", "Setelan dicadangake", "Setelan dicadangkeun", "설정 백업됨", "設定をバックアップしました", "设置已备份", "Ajustes guardados", "Ajustes salvos", "सेटिंग बैकअप हुई", "تم نسخ الإعدادات");
        put("Cadangan gagal", "Backup failed", "Sandaran gagal", "Cadangan gagal", "Cadangan gagal", "백업 실패", "バックアップ失敗", "备份失败", "Error de copia", "Falha no backup", "बैकअप विफल", "فشل النسخ الاحتياطي");
        put("Pengaturan dipulihkan", "Settings restored", "Tetapan dipulihkan", "Setelan dipulihake", "Setelan dipulihkeun", "설정 복원됨", "設定を復元しました", "设置已恢复", "Ajustes restaurados", "Ajustes restaurados", "सेटिंग पुनर्स्थापित हुई", "تمت استعادة الإعدادات");
        put("File cadangan tidak valid", "Invalid backup file", "Fail sandaran tidak sah", "File cadangan ora valid", "File cadangan teu valid", "잘못된 백업 파일", "無効なバックアップファイル", "备份文件无效", "Archivo no válido", "Arquivo inválido", "अमान्य बैकअप फ़ाइल", "ملف نسخ غير صالح");
        put("File tidak bisa dibuka", "Could not open the file", "Fail tidak dapat dibuka", "File ora bisa dibukak", "File teu bisa dibuka", "파일을 열 수 없음", "ファイルを開けません", "无法打开文件", "No se pudo abrir", "Não foi possível abrir", "फ़ाइल नहीं खुल सकी", "تعذر فتح الملف");
        put("WaveBeat memakai akun YouTube Music yang kamu hubungkan untuk Beranda, playlist, suka, dan riwayatmu.", "WaveBeat uses the YouTube Music account you connect for your Home, playlists, likes, and history.", "WaveBeat menggunakan akaun YouTube Music yang anda hubungkan untuk Laman utama, senarai main, suka, dan sejarah anda.", "WaveBeat nganggo akun YouTube Music sing kokhubungake kanggo Omah, playlist, suka, lan riwayatmu.", "WaveBeat make akun YouTube Music anu disambungkeun keur Imah, playlist, suka, jeung riwayat anjeun.", "WaveBeat는 연결한 YouTube Music 계정을 홈, 플레이리스트, 좋아요, 기록에 사용합니다.", "WaveBeatは接続したYouTube Musicアカウントをホーム、プレイリスト、いいね、履歴に使います。", "WaveBeat 使用你连接的 YouTube Music 账户来显示首页、播放列表、喜欢和历史记录。", "WaveBeat usa tu cuenta de YouTube Music para Inicio, listas, favoritos e historial.", "O WaveBeat usa sua conta do YouTube Music para Início, playlists, curtidas e histórico.", "WaveBeat आपके YouTube Music खाते का उपयोग होम, प्लेलिस्ट, पसंद और इतिहास के लिए करता है।", "يستخدم WaveBeat حساب YouTube Music الذي تربطه للرئيسية وقوائم التشغيل والإعجاب والسجل.");
        put("Sesi login tersimpan di HP ini dan hanya dikirim ke YouTube Music.", "Your sign-in session stays on this phone and is only sent to YouTube Music.", "Sesi log masuk kekal di telefon ini dan hanya dihantar ke YouTube Music.", "Sesi login kasimpen ing HP iki lan mung dikirim menyang YouTube Music.", "Sesi login kasimpen di HP ieu jeung ngan dikirim ka YouTube Music.", "로그인 세션은 이 휴대폰에 저장되며 YouTube Music에만 전송됩니다.", "ログインセッションはこのスマホに保存され、YouTube Musicにのみ送信されます。", "登录会话保存在此手机上，仅发送给 YouTube Music。", "Tu sesión queda en este teléfono y solo se envía a YouTube Music.", "Sua sessão fica neste celular e só é enviada ao YouTube Music.", "लॉगिन सत्र इस फ़ोन में रहता है और केवल YouTube Music को भेजा जाता है।", "تبقى جلسة تسجيل الدخول على هذا الهاتف وتُرسل فقط إلى YouTube Music.");
        put("Izin lokasi perkiraan hanya diminta bila bahasa atau wilayah konten diatur Otomatis dari lokasi, hanya untuk menentukan negara konten.", "Approximate location is only requested when content language or region is set to Automatic from location, only to work out the content country.", "Lokasi anggaran hanya diminta apabila bahasa atau wilayah kandungan ditetapkan Automatik dari lokasi, hanya untuk menentukan negara kandungan.", "Izin lokasi kira-kira mung dijaluk yen basa utawa wilayah konten disetel Otomatis saka lokasi, mung kanggo nemtokake negara konten.", "Izin lokasi kira-kira ngan dipenta lamun basa atawa wilayah eusi disetel Otomatis tina lokasi, ngan keur nangtukeun nagara eusi.", "대략적인 위치는 콘텐츠 언어나 지역이 위치에서 자동으로 설정된 경우에만 콘텐츠 국가를 정하기 위해 요청됩니다.", "おおよその位置は、コンテンツの言語や地域が位置から自動の場合に、国を決めるためだけに求められます。", "仅当内容语言或地区设为根据位置自动时，才会请求大致位置，仅用于确定内容国家。", "La ubicación aproximada solo se pide si el idioma o la región están en Automático según ubicación, solo para el país del contenido.", "A localização aproximada só é pedida se o idioma ou a região estiverem em Automático pela localização, só para o país do conteúdo.", "अनुमानित स्थान केवल तब मांगा जाता है जब सामग्री भाषा या क्षेत्र स्थान से स्वचालित हो, केवल देश तय करने के लिए।", "لا يُطلب الموقع التقريبي إلا إذا كانت لغة المحتوى أو منطقته تلقائية من الموقع، فقط لتحديد بلد المحتوى.");
        put("WaveBeat tidak melacak lokasimu terus-menerus di latar belakang dan tidak menyimpan koordinatmu.", "WaveBeat does not track your location continuously in the background and does not store your coordinates.", "WaveBeat tidak menjejaki lokasi anda berterusan di latar belakang dan tidak menyimpan koordinat anda.", "WaveBeat ora nglacak lokasimu terus-terusan ing latar lan ora nyimpen koordinatmu.", "WaveBeat teu ngalacak lokasi anjeun terus-terusan di latar jeung teu nyimpen koordinat anjeun.", "WaveBeat는 배경에서 위치를 계속 추적하지 않으며 좌표를 저장하지 않습니다.", "WaveBeatはバックグラウンドで位置を追跡し続けず、座標も保存しません。", "WaveBeat 不会在后台持续追踪你的位置，也不保存你的坐标。", "WaveBeat no rastrea tu ubicación en segundo plano ni guarda tus coordenadas.", "O WaveBeat não rastreia sua localização em segundo plano nem guarda suas coordenadas.", "WaveBeat पृष्ठभूमि में आपका स्थान लगातार ट्रैक नहीं करता और निर्देशांक नहीं रखता।", "لا يتتبع WaveBeat موقعك باستمرار في الخلفية ولا يخزن إحداثياتك.");
        put("Unduhan, cache, favorit, dan pengaturan tersimpan di HP ini.", "Downloads, cache, favourites, and settings are stored on this phone.", "Muat turun, cache, kegemaran, dan tetapan disimpan di telefon ini.", "Undhuhan, cache, favorit, lan setelan kasimpen ing HP iki.", "Unduhan, cache, favorit, jeung setelan kasimpen di HP ieu.", "다운로드, 캐시, 즐겨찾기, 설정은 이 휴대폰에 저장됩니다.", "ダウンロード、キャッシュ、お気に入り、設定はこのスマホに保存されます。", "下载、缓存、收藏和设置都保存在此手机上。", "Descargas, caché, favoritos y ajustes se guardan en este teléfono.", "Downloads, cache, favoritos e ajustes ficam neste celular.", "डाउनलोड, कैश, पसंदीदा और सेटिंग इस फ़ोन में रहती हैं।", "تُحفظ التنزيلات وذاكرة التخزين والمفضلة والإعدادات على هذا الهاتف.");
        put("Laporan diagnostik yang kamu salin tidak berisi email, lokasi, token, atau data akun.", "The diagnostics report you copy contains no email, location, tokens, or account data.", "Laporan diagnostik yang anda salin tidak mengandungi e-mel, lokasi, token, atau data akaun.", "Laporan diagnostik sing kok salin ora isi email, lokasi, token, utawa data akun.", "Laporan diagnostik anu disalin teu ngandung email, lokasi, token, atawa data akun.", "복사하는 진단 보고서에는 이메일, 위치, 토큰, 계정 데이터가 없습니다.", "コピーする診断レポートにメール、位置、トークン、アカウントデータは含まれません。", "你复制的诊断报告不含邮箱、位置、令牌或账户数据。", "El informe que copias no contiene correo, ubicación, tokens ni datos de cuenta.", "O relatório copiado não contém e-mail, localização, tokens nem dados da conta.", "आपकी कॉपी की गई निदान रिपोर्ट में ईमेल, स्थान, टोकन या खाता डेटा नहीं है।", "لا يحتوي تقرير التشخيص المنسوخ على بريد أو موقع أو رموز أو بيانات حساب.");
        put("Lirik diambil dari layanan lirik pihak ketiga; cover bergerak dari Apple Music.", "Lyrics come from third-party lyric services; animated covers come from Apple Music.", "Lirik datang dari perkhidmatan lirik pihak ketiga; sampul bergerak dari Apple Music.", "Lirik dijupuk saka layanan lirik pihak katelu; cover obah saka Apple Music.", "Lirik dicokot tina layanan lirik pihak katilu; cover gerak tina Apple Music.", "가사는 제3자 가사 서비스에서, 움직이는 커버는 Apple Music에서 옵니다.", "歌詞は第三者の歌詞サービスから、動くカバーはApple Musicから来ます。", "歌词来自第三方歌词服务；动态封面来自 Apple Music。", "Las letras vienen de servicios externos; las portadas animadas, de Apple Music.", "As letras vêm de serviços externos; as capas animadas, do Apple Music.", "गीत तृतीय-पक्ष गीत सेवाओं से आते हैं; चलता कवर Apple Music से।", "تأتي الكلمات من خدمات خارجية؛ والأغلفة المتحركة من Apple Music.");
        put("WaveBeat tidak membundel pustaka kode pihak ketiga; aplikasi dibangun dengan API Android bawaan.", "WaveBeat bundles no third-party code libraries; it is built with built-in Android APIs.", "WaveBeat tidak membundel pustaka kod pihak ketiga; ia dibina dengan API Android terbina dalam.", "WaveBeat ora mbundel pustaka kode pihak katelu; aplikasi dibangun nganggo API Android bawaan.", "WaveBeat teu ngabundel pustaka kode pihak katilu; aplikasi diwangun make API Android bawaan.", "WaveBeat는 제3자 코드 라이브러리를 포함하지 않으며 내장 Android API로 만들어졌습니다.", "WaveBeatは第三者のコードライブラリを含まず、Android標準APIで作られています。", "WaveBeat 不捆绑第三方代码库；它使用 Android 内置 API 构建。", "WaveBeat no incluye librerías de terceros; usa API integradas de Android.", "O WaveBeat não inclui bibliotecas de terceiros; usa APIs do Android.", "WaveBeat में तृतीय-पक्ष कोड लाइब्रेरी नहीं हैं; यह Android API से बना है।", "لا يضم WaveBeat مكتبات برمجية خارجية؛ بُني بواجهات Android المدمجة.");
        put("Font yang dipakai berlisensi SIL Open Font License 1.1:", "Fonts used are under the SIL Open Font License 1.1:", "Fon yang digunakan berlesen SIL Open Font License 1.1:", "Font sing dienggo lisensine SIL Open Font License 1.1:", "Font anu dipake lisensina SIL Open Font License 1.1:", "사용된 글꼴은 SIL Open Font License 1.1입니다:", "使用フォントはSIL Open Font License 1.1です：", "使用的字体采用 SIL Open Font License 1.1：", "Fuentes bajo SIL Open Font License 1.1:", "Fontes sob SIL Open Font License 1.1:", "फ़ॉन्ट SIL Open Font License 1.1 के तहत हैं:", "الخطوط المستخدمة برخصة SIL Open Font License 1.1:");
        put("Layanan konten dan lirik:", "Content and lyric services:", "Perkhidmatan kandungan dan lirik:", "Layanan konten lan lirik:", "Layanan eusi jeung lirik:", "콘텐츠 및 가사 서비스:", "コンテンツと歌詞のサービス：", "内容与歌词服务：", "Servicios de contenido y letras:", "Serviços de conteúdo e letras:", "सामग्री और गीत सेवाएँ:", "خدمات المحتوى والكلمات:");
        put("Nama dan merek layanan di atas milik pemiliknya masing-masing.", "The service names and brands above belong to their respective owners.", "Nama dan jenama perkhidmatan di atas milik pemilik masing-masing.", "Jeneng lan merek layanan ing ndhuwur duweke sing duwe dhewe-dhewe.", "Ngaran jeung merek layanan di luhur milik nu bogana sewang-sewangan.", "위 서비스 이름과 브랜드는 각 소유자에게 속합니다.", "上記サービスの名前とブランドは各所有者に属します。", "上述服务名称和品牌归其各自所有者所有。", "Los nombres y marcas pertenecen a sus propietarios.", "Os nomes e marcas pertencem aos seus donos.", "उपरोक्त सेवा नाम और ब्रांड उनके मालिकों के हैं।", "أسماء الخدمات وعلاماتها ملك لأصحابها.");
        put("Unduh hanya lewat Wi-Fi aktif, sambungkan Wi-Fi dulu untuk mengunduh", "Download only on Wi-Fi is on, connect to Wi-Fi first to download", "Muat turun hanya melalui Wi-Fi aktif, sambungkan Wi-Fi dahulu untuk memuat turun", "Undhuh mung liwat Wi-Fi aktif, sambungake Wi-Fi dhisik kanggo ngundhuh", "Unduh ngan lewat Wi-Fi aktif, sambungkeun Wi-Fi heula keur ngunduh", "Wi-Fi에서만 다운로드가 켜져 있습니다. 먼저 Wi-Fi에 연결하세요", "Wi-Fiでのみダウンロードが有効です。先にWi-Fiに接続してください", "仅 Wi-Fi 下载已开启，请先连接 Wi-Fi", "Descarga solo con Wi-Fi activada, conéctate primero", "Baixar só no Wi-Fi ativo, conecte-se primeiro", "केवल Wi-Fi डाउनलोड चालू है, पहले Wi-Fi से जुड़ें", "التنزيل عبر Wi-Fi فقط مفعّل، اتصل بـ Wi-Fi أولًا");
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
