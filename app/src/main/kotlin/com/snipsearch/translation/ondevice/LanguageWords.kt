package com.snipsearch.translation.ondevice

/**
 * More of each language's common words, after [SourceLanguageGuess]'s function words: frequent in Android's own
 * interface texts and in the FLORES-200 dev sentences, and rare in English there. English has the most, as a
 * screen has to be clearly something else before Detect leaves it.
 */
internal val COMMON_WORDS: Map<String, Set<String>> = mapOf(
    "en" to words(
        "we our us my she him what why how here today tomorrow yesterday tonight morning week month hour hours " +
        "minutes ago soon late early please thanks thank sorry hello yes yeah okay good great nice best better " +
        "love like likes know think want need going gonna got getting coming let look looking looks help home " +
        "house work working day night friend friends family people person name email address password account " +
        "sign log send sent receive received message messages chat reply photo photos picture video videos watch " +
        "listen music play game games news weather food water coffee money price buy sell sold add cart shop " +
        "store order orders delivery shipping return free deal deals save sale stock size color black white red " +
        "green blue left right top bottom open close closed start stop done finish finished edit delete remove " +
        "copy paste download downloads install installed update updates version file files folder page pages " +
        "link links website online offline search find found view viewed read write show hide next previous " +
        "continue cancel skip retry again always never maybe really very much many few little big small long " +
        "short high low full empty old young last first second until since still already almost enough together " +
        "every everyone something anything nothing someone review reviews report issue error failed failing " +
        "loading tests test build code data learn changes history profile about privacy terms policy security " +
        "notifications sound display battery storage network connected available they has allows which other " +
        "unlock most more but when were time some their there also its if device only been while up may than new " +
        "world out after screen make said these often even country who into his during would access off phone " +
        "used call being year try countries without using however those way both get now because made should " +
        "such different years change them through where around called well tap then another lock between " +
        "fingerprint known th city travel down take before back turn number request longer language must three " +
        "foreground things light usually against means children though century isn devices activity events " +
        "experience times allow run million although tourist successful unsuccessful requesting limited calls " +
        "including visit each able areas enter same based especially too requires user knowledge become least " +
        "could don stay along season north calling needed might within power government across check pattern " +
        "space organization scientists islands energy reported four problems less offer yourself summer turned " +
        "level near allowed company event started shared emergency changed bring several took town ice own class " +
        "makes physical provide held modify does support couldn track building outside common ground group " +
        "nearby connect recognized days income became book television likely west winds did according traveling " +
        "considered located scene sometimes learning lenses easily requirements permits permission shortcut " +
        "supported press built quickly languages additional switch select choose sure attempts authorities " +
        "either length required keep involved put having others unavailable seconds increase whether away",
    ),
    "de" to words(
        "werden um wurde einer zum einem er am können diese durch sein haben ermöglicht vor gerät wurden mehr " +
        "keine während ihre zur entsperrung du eines dieser gibt menschen anderen bis vom sehr viele andere " +
        "sagte waren meisten gegen beim einige erfolgreich etwa sollten ohne alle zeit dann da seine dies hatte " +
        "jahr verwenden oft zwei seiner obwohl immer unter sollte deine stadt welt jedoch ändern deinem heute " +
        "wir dein verfügbar machen ab weitere ländern selbst daten jahre einmal zwischen seit",
    ),
    "fr" to words(
        "votre peut pays autres ils bien peuvent après écran déblocage appareil même leur faire également sa " +
        "deux sous vers fait premier autre entre était avoir réseau moins avant pendant utiliser carte permet " +
        "cours déclaré personnes souvent cela appli avait lorsque plupart certains sans très où elle depuis ses " +
        "état système téléphone fois environ monde lors accéder soit jour tous autorise données clé dont demande " +
        "modifier plan nombreux partie appuyez contre peu ville nous ans certaines nord elles appels années " +
        "nombre",
    ),
    "es" to words(
        "aplicación ha permite durante desde desbloqueo tu forma pueden entre dispositivo pantalla solo otros " +
        "estado servicio parte tiempo personas primer lugar país hacer gran tiene hacia años aplicaciones había " +
        "vez dos tipo luego han esto estos obstante posible cerca teléfono datos países mayor sistema otras modo " +
        "quienes servicios acceder cualquier donde contra antes menos debe mientras día otro ciudad además " +
        "algunos todos sea después uno podido trabajo cuenta frecuencia año existen todo llamada mensajes plano " +
        "muchos bien través llamadas acceso",
    ),
    "it" to words(
        "dell stato cui consente sblocco parte nella dal tra questa sul ad prima può possono ai degli dalla alle " +
        "persone dispositivo solo anni primo loro stati durante modo sulla servizi secondo alcuni rete sia " +
        "richiesta uno città tramite spesso altre stata dall schermo senza dopo possibile nell altri tipo circa " +
        "nei applicazione dati verso oltre momento tempo lavoro tuo questi servizio dichiarato mondo seguito ora " +
        "altro nelle sistema tuttavia fino suo corso ed dove fu ancora alcune queste numero telefono",
    ),
    "pt" to words(
        "ser permite desbloqueio pessoas pelo podem até dispositivo tela outros foram tempo eles pela rede " +
        "durante anos sobre país possível forma alguns sem primeiro fazer mesmo após entre serviços há seus " +
        "parte nos dia vezes maioria sistema tipo apenas onde deve antes algumas muitas chip serviço países " +
        "então plano aos grande todos ter este têm toque qualquer maior nas dados ainda ano muitos cerca outras " +
        "cidade bem menos novo trabalho às segundo além seja sendo depois contra mundo era geralmente",
    ),
    "nl" to words(
        "worden ze werd kunnen meer andere hebben hiermee moet maken mensen apparaat al hun zo gebruikt tijd " +
        "eerste alleen na vaak opnieuw alle waren waar ontgrendeling zou werden kunt gaan tijdens twee hebt " +
        "staat zoals landen dag jaar wat tegen toen toegang wel onder wanneer sommige omdat grote volgens zelfs " +
        "netwerk goed pukcode manier hoewel plaats mogelijk tussen nu gebruiken nieuwe uur scherm verschillende " +
        "steeds meeste beschikbaar zonder auto gebruik één zei zal ontgrendelen probeer tik af aantal waardoor " +
        "zien",
    ),
    "pl" to words(
        "aplikacji aby gdy roku można tym ze zezwala mogą podczas jako często także pod sieci innych jego ekranu " +
        "dostęp przy albo aplikacja lat ponownie niż wiele usług urządzenie więcej ich osób bez danych będzie " +
        "typu przed wielu tej aplikację tych pozwala kraju wiadomości ludzi był która choć ponieważ których kod " +
        "odblokowania nawet większość połączenia możesz pierwszym czas około również nad ta inne połączenie czy " +
        "urządzenia sposób którzy wieku te żądanie mieć połączeń kliknij został wszystkich świecie dzięki kilka " +
        "jednak też",
    ),
    "cs" to words(
        "aplikaci aplikace zařízení pokud při než byla během bylo který přes odemknutí mohou před roce více " +
        "další přístup své jen mají některé zemi sítě pomocí tato první byly což znovu jejich odblokování mezi " +
        "protože velmi můžete připojení většina lidí pouze již kteří poté obvykle používat země kolem zkuste " +
        "zprávy lidé století kdy dispozici této oznámení lze podle nelze tyto byli popředí volání budou části " +
        "kódem funkce oprávnění tohoto typu mít požadavek příliš nejsou díky například telefonu úspěšně pak mil " +
        "zatímco čtení jste služeb aplikací síť tuto tím jiné několik řekl žádost zadejte prstu téměř účelem " +
        "zemí kromě různých později měl kvůli získat proběhlo pracovní místní hlavní informace použít organizace " +
        "vlastní zemích velké světě město světa stejně mezinárodní všechny některých všech způsobem včetně " +
        "kterou svou těchto možná místo hodin zámek města",
    ),
    "sv" to words(
        "appen andra efter tillåter många detta kommer här upp hade än vara din vill genom skulle dessa alla där " +
        "sin ta första vissa år dig utan mot ofta upplåsning ha enheten bara gör måste appar människor igen två " +
        "vilket flesta sedan få kod kort sätt eftersom ut samtal dess tid några försök se tryck sina olika komma " +
        "åt mellan sa ditt går använda ange längre grund nya gick innan länder vi inom både använder talet då " +
        "tidigare bli vad deras",
    ),
    "tr" to words(
        "verir büyük diğer izin tarafından şekilde bazı kilidi nın zaman açma fazla ın yeni genellikle tüm iyi " +
        "uygulama ilk uygulamanın izni sahip farklı küçük bulunan üzerinde kilidini ilgili az geri çoğu vardır " +
        "yaklaşık etti uygulamaya karşı un birçok dan önce gelen devam yer ayrıca ekran tek başka iki olabilir " +
        "ses isteği fakat ağ önemli olduğu yüksek uzun daki oldu tekrar saat nin özel aynı parmak olduğunu yıl " +
        "yeniden yalnızca eski ön çağrı sadece deneyin doğru alan dokunun bile telefon üzerinden",
    ),
    "ca" to words(
        "en aplicació està tot permet van altres sol durant als sobre han poden després ho manera dispositiu " +
        "pantalla desbloqueig ara anys aplicacions xarxa pel país primer temps majoria dia té serveis des havia " +
        "abans gran sovint ja telèfon països dir estan aquests diferents veure lloc sistema vols món dades " +
        "servei qualsevol què tipus informació uns alguns torna avui tant moltes així fa hora pla molts fet " +
        "ciutat us missatges tenen haver trucades teva nord primera gent persones accedir mentre bé",
    ),
    "da" to words(
        "din denne op appen da tillader andre mange mere få disse år kun blevet ud alle ofte første uden se mod " +
        "oplåsning dem anden før selvom hvilket blive kunne samt dig del dit dag flere opkald måde fleste ville " +
        "mennesker tilbage igen tryk omkring både selv nu brug sagde mest adgang enhed kort forskellige tid sin " +
        "mens lande ingen giver siden ind gang længere forbindelse stadig prøv mellem sted noget bør bruge dog " +
        "grund tidligere dine sidste komme betyder pinkode",
    ),
    "et" to words(
        "teie rakendusel mille pärast võimaldab aastal välja kas aasta võivad enne rakendus isegi avamine puhul " +
        "kõige uuesti lubab vastu tagasi ajal kood umbes ütles olid sisse kasutada kuna ole neid avamise poole " +
        "kuigi jaoks samuti osa juurde mitte kohta sellest tõttu kaudu proovige sageli jooksul saadaval teil " +
        "saada mõned eest veel enamik maailma vaja tavaliselt oleks koodi puudutage seadme saa kuni ilma olema " +
        "saanud tuleb enam võrgu tähendab õnnestus korda sisestage esiplaanil tema sai sellele peab teiste vaid " +
        "eriti vahel",
    ),
    "fi" to words(
        "sovelluksen lukituksen vuonna käyttää antaa eri uudelleen jonka sallii noin vaikka koodi sovellus yli " +
        "voivat osa kortin jopa aikana näytön käyttöön kautta joiden sanoi kuitenkin tämän lisää kaikki yleensä " +
        "voit vuoden sitten ollut paljon enemmän tulee niiden olivat onnistunut poista laitteen saattaa ihmiset " +
        "jo voidaan monet koodilla yritä siihen käytä lukitus avaus joten käytöstä ilman napauttamalla myöhemmin " +
        "edelleen tuli jossa kuuluu käytössä muuta vastaan näin etualan uuden aina ajan heidän saattavat koko " +
        "esimerkiksi päällä tällä palveluja tarkoittaa sai saa pois",
    ),
    "hu" to words(
        "alkalmazás számára más lehetővé teszi amikor szerint méret új néhány két sikerült első kód nincs egyik " +
        "való gyakran során ben ezek újra feloldás következő ahol le található miatt mivel általában engedélyezi " +
        "akik ország bár akkor helyi es előtt eszköz lévő mely például legtöbb áll érdekében aki emberek majd " +
        "szolgáltatás fog adott koppintson azonban felé számos pedig próbálja mindig keresztül alatt további " +
        "rendszer amit között hosszú amelyek egyes annak nagyobb bizonyos alkalmazásnak előtérben voltak ma " +
        "különböző hívás alkalmazások nélkül hozzáférés másik",
    ),
    "id" to words(
        "aplikasi perangkat layanan mengizinkan layar kota sebagian jaringan laut berbeda memungkinkan coba izin " +
        "berbagai setelan telepon mobil pesan ketuk sidik ponsel situs mulai fitur gagal berhasil kecepatan " +
        "meskipun notifikasi terhubung dingin yaitu aktivitas perusahaan kartu warga tanggal kondisi pola " +
        "pribadi informasi mil berarti memulai menit konten terbatas ditemukan sandi posisi hukum badai sulit " +
        "internasional penyimpanan detik dimulai ilmuwan biaya lewat turis kuncinya seluler otomatis mengirim " +
        "darurat aktifkan tombol tingkat kasus energi korban maupun sejumlah punya maskapai nomor fisik guna " +
        "kantor mencoba tarif dinonaktifkan pembuka selanjutnya kode kecelakaan televisi menciptakan demikian " +
        "wisatawan akun baterai izinkan kontak menampilkan diaktifkan mengamati mendukung menghapus setel " +
        "melewati poin tentara persen kelompok setidaknya populer wisata kemampuan persyaratan salju reguler " +
        "melacak aturan batasan terkait lokal dihapus upaya simpan cocok standar kendaraan pengunjuk pajak " +
        "stasiun sedangkan pernyataan mencakup jenderal pasar membutuhkan olahraga hewan fase terkadang " +
        "bervariasi masukan aksesibilitas dibatasi kebijakan berbagi teman perilaku memengaruhi merekam " +
        "mewajibkan tata bandara resmi diperkirakan menandai jembatan tim memakai mantan uang publik ilegal " +
        "siswa berwenang daring kesehatan nyaman pikir nyaris medis dibangun dibanding tersebut tahun banyak " +
        "menjadi satu negara kunci beberapa lain mungkin sekitar sebagai menggunakan besar merupakan tempat hari " +
        "sebuah selama atas secara setelah baru dunia lalu waktu harus lagi panggilan pertama",
    ),
    "ms" to words(
        "membenarkan peranti perkhidmatan beliau rangkaian skrin syarikat cuba telefon semula berjaya bandar " +
        "berbeza laluan tetapan baharu cap aktiviti tempatan berkenaan kira sejuk tentera pelbagai bumi mesej " +
        "nombor peribadi maklumat sebahagian kuasa kanak laman bermaksud perkara ciri terhad mod alih rakan " +
        "kandungan menyertai kelajuan sekiranya kongsi sebarang memulakan menghantar kad kedudukan pelancongan " +
        "fail kebenaran kelantangan storan berkuasa badan dijangka stesen kes awam sukar sukan dipanggil minit " +
        "tempoh benarkan kod mula perkataan menyokong tetapkan keselamatan betul kadar saintis ribut " +
        "bagaimanapun iaitu antarabangsa melancong corak fizikal balas berbanding disambungkan penderia kekal " +
        "berdekatan kekunci percubaan imej lepas dibina tukar akaun suai isyarat seterusnya bunyi sentiasa " +
        "kenderaan perasaan pegawai ais sebilangan raja moden bateri kecemasan amat asas reka sahaja hidupkan " +
        "keperluan bermula mesti dihidupkan kawalan sesetengah menukar perubatan pusingan sebenar pembinaan " +
        "televisyen taufan kesan matahari peratus talian haiwan tarikan terutamanya lawatan salji meneruskan " +
        "tahap memandu hujung mel hantar jalankan kaedah ejen filem kemas penunjuk persendirian sokongan segi " +
        "kebangsaan mangsa kemalangan berhampiran jeneral organisma pasaran fasa kemahiran tingkap tasik " +
        "kebolehaksesan paparan menjejaki senarai merosakkan rantau disokong apl kunci kepada ia lain tahun satu " +
        "tersebut sebagai buka negara merupakan mungkin menjadi menggunakan secara banyak tempat masa beberapa " +
        "hari sebuah dua lagi dunia panggilan semua sama atas pertama",
    ),
    "lt" to words(
        "programai leidžiama operatoriaus pasirinkimo galima naudojant prieš daugiau nei turi žmonių nors jo " +
        "metų dažnai naudoti kodą bus metu būtų ribojimo jūsų todėl pasiekti ekrano tiek programos nėra kurių " +
        "kuris bei paprastai panaikinimo net užklausa tam kurios programa kartą vaizdo maždaug pagal tinklo " +
        "norite jos už darbo galite ant jį nepavyko ryšio vienas viena daugelis ši dabar nustatyti kas " +
        "palieskite programą vis kurioje pasaulio vietos paslaugos kuri nebuvo laiko tipas žmonės šiandien kitų " +
        "val tada kurį jau šį šių sėkmingai",
    ),
    "lv" to words(
        "tika ļauj lietotnei jūsu līdz notiek gadā taču jo nekā laikā gada pa daudz izmantot pirms savu " +
        "atbloķēšanas šī bieži tomēr gadu pat lietotnes jums izmantojot viņi parasti lietotne pret piemēram " +
        "valsts veida būtu pakalpojumu iespējams viena atrodas varētu kur šajā nozīmē piekļūt nevar šīs laika " +
        "atbloķēšana tīkla savā joprojām kurā daļa kuri citu tālruņa vietas viņu cilvēkiem darba dēļ nebija " +
        "viens valstīs vien bez informāciju būs pieskarieties ierīces kuras mēģiniet kuru tad īpaši pasaules " +
        "savas vēlreiz ekrāna tiem pirksta",
    ),
    "ro" to words(
        "ar permite pot multe prin toate aplicației dintre cele timp unei acestea timpul unui parte alte această " +
        "într codul fără spre trebuie mare doar fie există decât cea unele le ani mod aplicații către ai putea " +
        "loc puțin deblocarea până nou vor chiar te lor fața cât privind astfel servicii peste majoritatea " +
        "deblocare unde avut precum două înainte lucru aceste țară serviciu despre nevoie cum aplicația deoarece " +
        "dispozitiv primul asemenea atât oferă acum trebui aceasta avea jurul declarat atinge încearcă",
    ),
    "sk" to words(
        "aplikácii odomknutie boli ich môžu ste aplikácie počas prístup siete aplikácia ktorí veľa ľudí majú " +
        "pomocou pretože medzi niektoré správy zariadenie rokov svoje mali tieto táto pričom znova dispozícii " +
        "okolo väčšina zariadenia ktorej svojej môžete tejto mať napríklad informácie úspešné skúste všetky " +
        "kódom krajiny možno spoločnosti spoločnosť storočia budú ľudia zvyčajne nastavenia čítať ďalšie popredí " +
        "kvôli uviedol týchto žiadosť zariadení typom teraz svoj žiadne takmer iné neskôr povedal zadajte prsta " +
        "tým iných svoju žiada povolenie používať späť niekoľko skôr mesto hoci preto najmä získať sieť krajine " +
        "vďaka aplikáciu príliš svete zároveň sveta rovnako ešte tohto telefón svojho deň dokonca ktorého miesta " +
        "napriek služieb úplne všetko zmeniť upozornenia krajinách dvoch deti pravdepodobne svojich ktorú " +
        "niekedy množstvo lode menej krajín nastaviť aplikácií čase spôsob niektorých použiť potrebné nebola " +
        "túto vedci míľ rýchlosť",
    ),
    "sl" to words(
        "aplikaciji zaradi leta jih omogoča odklepanje želite bila tem pred aplikacije tega mogoče veliko bilo " +
        "jo vse samo prek aplikacija saj kar nekaj že niso ima bodo pogosto omrežja storitev način znova naj " +
        "voljo kartice boste kodo druge okoli bili aplikacijo te ob ljudi vedno drugih brez dostop del ker " +
        "čeprav storitve morda poskusite proti danes zahteva drugi podatkov zaslona vseh tej uspelo večina treba " +
        "običajno države pomeni skoraj mesto napravo dovoljuje bližini dotaknite prvi država svoje bolj " +
        "odklepanja vrste",
    ),
    "vi" to words(
        "thể dụng động ứng công sự số năm lại việc thông hình thành theo hiện mở đầu thiết đang nhà vụ qua phép " +
        "trước hơn kết gia chỉ độ thường sử bằng cấp đi sau cách quan định cầu gọi thực quốc chính dịch phát " +
        "nước dùng hãy tin cả thế năng thời ngày rằng nên báo nhưng cuộc bộ bản tính tiếp khóa nhận mà chúng học " +
        "hàng yêu rất địa vì điều đặt giới ảnh chuyển họ lịch",
    ),
    "ru" to words(
        "приложение может сможет более которые быть были является году только того который где будет можно " +
        "доступ через приложения этого даже карты некоторые чем использовать есть же года со больше других код " +
        "разблокировки удалось хотя запрос очень всех без часто под людей сети нажмите люди однако данные " +
        "устройства около устройство несколько должны том экрана себя обычно лет часть страны собой эти всего " +
        "настройки разблокировка них была которая режим вам режиме один поэтому которых времени ещё нужно много " +
        "человек большинство которое разблокировку",
    ),
    "uk" to words(
        "які через під із було додаток того якщо дозволяє можуть після чи більше цей розблокування можна багато " +
        "році інших бути був має були часто ніж додатку деякі доступ тому року буде навіть лише все код зі по те " +
        "людей де пристрій мають допомогою років її дані була хоча яка їх без дуже ще люди мережі цього будь " +
        "приблизно вдалося оскільки країни використовувати щодо розблокувати екрана однак протягом більшість " +
        "запит налаштування отримувати пам близько об зазвичай режимі програмі означає карти цьому",
    ),
    "bg" to words(
        "ви приложението разрешава бъде бе други със само тези отключване както въпреки във няма тази достъп " +
        "услуги докато всички преди още част бъдат също без повече му приложение чрез хора малко приложения една " +
        "вече този повечето тъй години един устройството екрана обикновено отново над върху дори бил имат план " +
        "начин хората данни път където няколко докоснете различни пин бяха мрежа между успешно отключването все " +
        "били опитайте съобщения сте срещу промяна би година връзка км им век карта под можете функцията",
    ),
)

/** Word endings common in one language, or in two close ones, and rare in the others: inflected words are seldom in a list. */
internal val COMMON_ENDINGS: Map<String, Set<String>> = mapOf(
    "de" to words("hen ungen lich iert lten hren erung liche eben tzt hmen keit eise nnt heit ßen ufen ität haft tellt zeit sst eich hlen"),
    "fr" to words("eur ité ées eurs aux ère aient aires eux rait sée rez sez ème née ités oir mment aine vée rée tez ecter sque"),
    "es" to words("ión iones dad encia iento ría arse aron cto ían arios ieron"),
    "it" to words("ione ato ioni ità nza enti tto iare nno ggio atore arsi ivi ersi tano dono onali bbe sci erà gono ibili cata cco"),
    "pt" to words("ção ões dade são ência gem aram ário nha har iro ível indo rão tão ças lho nho lha eira ião ável"),
    "nl" to words("erd ijk jke atie heid aar eerde even teit etten ieke epen ctie teld orden ijd uwen ggen aken tieve igd aag eert delen"),
    "pl" to words("ych ego wanie ści cji wać ość iej nym tów owe owy ają wania ków zyć ymi cja wane ące ienia wej ała kich"),
    "cs" to words("ání ení ých ovat ého ních ním ové ího lní ění ají ské nout dní cké ují stí vní ící tní kou ými íte"),
    "sv" to words("rna ande ngar iska rade liga nska skt ghet erats rad heter heten cka lning mtal för änst äget"),
    "tr" to words("arı ını leri yor ına nın ında inin ilir ası rın ndan dır niz rini nız sine iği erin ayı lara yla ldı adı"),
    "ca" to words("ció ament cions itat eix sió ència tats tge lment xen gut tges gui nals ixi tius dors arà"),
    "da" to words("rne eret lige inger rede iske dte heder tede elig eligt ghed igere neste kald"),
    "et" to words("mine tud eks vad nud sid mise kse mist selt aks stada uste tab sest sega seid tega aid tuse ooni dega kku dada"),
    "fi" to words("ista taa stä iin ään llä seen ssä issa tää illa vät minen ksen usta ettu iset itä isia kset asta ihin ksia sesti"),
    "hu" to words("nak nek ése ása hoz ett ott tás eket ást sok okat ási ták ában ató sát ént ség ték tól yek ják kkal"),
    "id" to words("kan nya gan han atan lah uan pan kasi asan uran rasi rah tang uka wan dang tuk gkat bang diri litas oran utan"),
    "ms" to words("kan nya gan han atan uan pan lah asan rah tang iran dang gkap uran gsi yaan utan bang ggu laman oran diri tuk"),
    "lt" to words("imo yti kite imas ijos imą nės čių inio uoti nių yje iau ėte inis ėjo iją lių iama ėti uose omis inį imų"),
    "lv" to words("umu ijas ums anas šana ības šanu iju ēja ību umus nās jās juma ība jām tiem tās oties ņas īja ajā dīt āja"),
    "ro" to words("rea ază lor lui ată tul rile eze rul ții ția ită ică tea ște ând ție ați ală iile itate lul iei ări"),
    "sk" to words("ých vať ého ené ajú osť vanie ané šie ená ové kej ujú ený ení ými ným núť ním ácia eho ácie vania aný"),
    "sl" to words("nje nih nja ajo ijo nega ije kih ejo tev jena čno vno tno nju jih avi njem ikov lno kega itve iji jev"),
    "vi" to words("ơng ông anh ống yên ờng iên yền ởng ợng yết ành yến ảng iếu yện ớng ẳng iều êng ưng iển ước oại"),
    "ru" to words("ой ать ов ых ые ый тся ое ны ая ют ым ию ую ты ает нии ее ыми ость аться ием его ления"),
    "uk" to words("ня ати ні ів ити ою них ої ії ися ють ті ій ється ість ає ія іть ав ві ються ці ним ними"),
    "bg" to words("та ите то не ат ят ът ени лно ате ост ове ци ира ава ани ха ява лен ден лни щи тни вете"),
)

private fun words(list: String) = list.split(' ').toSet()
