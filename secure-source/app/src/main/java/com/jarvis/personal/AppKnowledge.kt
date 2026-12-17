package com.jarvis.personal

/**
 * Offline reference knowledge for common Android apps and file-manager layouts.
 * Actual installed apps are still discovered dynamically from launcher activities.
 */
object AppKnowledge {
    // Longer and more specific aliases appear first to avoid matching "Google" before "Google Maps".
    val aliases: List<Pair<String, String>> = listOf(
        "youtube music" to "youtubemusic", "यूट्यूब म्यूजिक" to "youtubemusic",
        "google maps" to "maps", "गूगल मैप्स" to "maps", "गूगल मैप" to "maps",
        "google photos" to "photos", "गूगल फोटोज" to "photos",
        "google drive" to "drive", "गूगल ड्राइव" to "drive",
        "google play store" to "playstore", "play store" to "playstore", "प्ले स्टोर" to "playstore",
        "files by google" to "filemanager", "file manager" to "filemanager", "files" to "filemanager",
        "filemanager" to "filemanager", "फाइल मैनेजर" to "filemanager",
        "फाइल मैनेजर" to "filemanager", "फाइल्स" to "filemanager",
        "whatsapp" to "whatsapp", "व्हाट्सएप" to "whatsapp", "वॉट्सऐप" to "whatsapp",
        "instagram" to "instagram", "इंस्टाग्राम" to "instagram", "इंस्टा" to "instagram",
        "facebook" to "facebook", "फेसबुक" to "facebook",
        "messenger" to "messenger", "मैसेंजर" to "messenger",
        "telegram" to "telegram", "टेलीग्राम" to "telegram",
        "snapchat" to "snapchat", "स्नैपचैट" to "snapchat",
        "chrome" to "chrome", "google chrome" to "chrome", "क्रोम" to "chrome", "गूगल क्रोम" to "chrome",
        "gmail" to "gmail", "जीमेल" to "gmail",
        "google" to "google", "गूगल" to "google",
        "camera" to "camera", "कैमरा" to "camera",
        "gallery" to "gallery", "गैलरी" to "gallery",
        "photos" to "photos", "फोटो" to "photos",
        "settings" to "settings", "सेटिंग्स" to "settings", "सेटिंग" to "settings",
        "phone" to "phone", "फोन" to "phone", "dialer" to "phone",
        "messages" to "messages", "message" to "messages", "मैसेज" to "messages", "संदेश" to "messages",
        "contacts" to "contacts", "कॉन्टैक्ट्स" to "contacts", "संपर्क" to "contacts",
        "clock" to "clock", "घड़ी" to "clock", "alarm" to "clock",
        "calendar" to "calendar", "कैलेंडर" to "calendar",
        "calculator" to "calculator", "कैलकुलेटर" to "calculator",
        "youtube" to "youtube", "यूट्यूब" to "youtube",
        "spotify" to "spotify", "स्पॉटिफाई" to "spotify",
        "amazon" to "amazon", "अमेज़न" to "amazon", "अमेजॉन" to "amazon",
        "flipkart" to "flipkart", "फ्लिपकार्ट" to "flipkart",
        "myntra" to "myntra", "मिंत्रा" to "myntra",
        "meesho" to "meesho", "मीशो" to "meesho",
        "phonepe" to "phonepe", "फोनपे" to "phonepe",
        "paytm" to "paytm", "पेटीएम" to "paytm",
        "google pay" to "gpay", "gpay" to "gpay", "गूगल पे" to "gpay",
        "bhim" to "bhim", "भीम" to "bhim",
        "maps" to "maps", "मैप्स" to "maps",
        "zomato" to "zomato", "जोमैटो" to "zomato",
        "swiggy" to "swiggy", "स्विगी" to "swiggy",
        "uber" to "uber", "उबर" to "uber",
        "ola" to "ola", "ओला" to "ola",
        "irctc" to "irctc", "आईआरसीटीसी" to "irctc",
        "truecaller" to "truecaller", "ट्रूकॉलर" to "truecaller",
        "reddit" to "reddit", "रेडिट" to "reddit",
        "twitter" to "x", "ट्विटर" to "x",
        "chatgpt" to "chatgpt", "चैटजीपीटी" to "chatgpt",
        "play store" to "playstore", "प्ले स्टोर" to "playstore"
    )

    fun appNameCandidates(canonical: String): List<String> =
        (listOf(canonical) + aliases.filter { it.second == canonical }.map { it.first })
            .distinct()

    private val folderMap: List<Pair<String, List<String>>> = listOf(
        "Download" to listOf("Download", "Downloads", "डाउनलोड"),
        "Documents" to listOf("Documents", "दस्तावेज़", "डॉक्यूमेंट"),
        "DCIM" to listOf("DCIM"),
        "Camera" to listOf("Camera", "कैमरा"),
        "Pictures" to listOf("Pictures", "तस्वीरें", "फोटो"),
        "Screenshots" to listOf("Screenshots", "स्क्रीनशॉट"),
        "Movies" to listOf("Movies", "Videos", "वीडियो"),
        "Music" to listOf("Music", "Audio", "संगीत"),
        "Android/media" to listOf("Android/media", "android media"),
        "Android" to listOf("Android"),
        "WhatsApp" to listOf("WhatsApp"),
        "Telegram" to listOf("Telegram")
    )

    fun fileFolderFor(command: String): String? {
        val s = command.lowercase()
        val fileManagerMentioned = listOf("file manager", "filemanager", "files by google", "फाइल मैनेजर", "फाइल्स")
            .any { s.contains(it) }
        if (!fileManagerMentioned) return null
        return folderMap.firstOrNull { (_, labels) ->
            labels.any { s.contains(it.lowercase()) }
        }?.first
    }

    fun fileFolderLabels(folder: String): List<String> =
        folderMap.firstOrNull { it.first.equals(folder, true) }?.second ?: listOf(folder)

    private val fileManagerTree = """
        Internal storage/
        ├── Alarms/
        ├── Android/
        │   ├── data/       [Android द्वारा सीमित; हर फ़ाइल ऐप को नहीं दिखती]
        │   ├── media/      [ऐप्स का media; folder नाम अलग हो सकते हैं]
        │   └── obb/        [Android द्वारा सीमित]
        ├── DCIM/
        │   └── Camera/
        ├── Documents/
        ├── Download/
        ├── Movies/
        ├── Music/
        ├── Notifications/
        ├── Pictures/
        │   └── Screenshots/
        ├── Podcasts/
        └── Ringtones/
        WhatsApp media का स्थान Android/WhatsApp version के अनुसार बदल सकता है।
    """.trimIndent()

    fun screenContext(appLabel: String): String {
        val label = appLabel.lowercase()
        val category = when {
            listOf("file", "files", "manager", "फ़ाइल", "फाइल").any { label.contains(it) } ->
                "File Manager structure: $fileManagerTree. फ़ोल्डर को स्क्रीन पर देखकर खोलना; Android/data और Android/obb पर सिस्टम प्रतिबंध लागू हो सकते हैं।"
            "youtube" in label ->
                "YouTube: Home, Shorts, Subscriptions, Search, Library, video player, comments और channel pages."
            "whatsapp" in label ->
                "WhatsApp: Chats, Updates, Communities, Calls, chat details, attachment picker और settings."
            "chrome" in label || "browser" in label ->
                "Browser: address/search bar, tabs, menu, downloads, bookmarks और webpage content."
            "instagram" in label ->
                "Instagram: Feed, Reels, Explore/Search, Messages, Profile, Stories और post actions."
            "facebook" in label ->
                "Facebook: Feed, Friends, Groups, Marketplace, Notifications, Menu और Messenger entry."
            "telegram" in label ->
                "Telegram: chat list, folders, search, channels, groups, message composer और attachments."
            "gmail" in label ->
                "Gmail: inbox, labels, search, compose, message list, message actions और attachments."
            "maps" in label ->
                "Maps: search, map, directions, saved places, route options और location controls."
            "settings" in label ->
                "Settings: search, network, connected devices, apps, display, sound, privacy और system sections."
            "play" in label ->
                "Play Store: Games, Apps, Search, app details, install/update buttons और account menu."
            "phonepe" in label || "paytm" in label || "gpay" in label ->
                "Payment app: home, scan/pay, balance, transaction history और profile; payment या money transfer से पहले user confirmation जरूरी."
            "amazon" in label || "flipkart" in label || "myntra" in label || "meesho" in label ->
                "Shopping app: home, categories, search, product details, cart, orders और account."
            else ->
                "सामान्य Android ऐप स्क्रीन: live accessibility tree से visible text, buttons, input fields और scrollable areas पहचानना."
        }
        return "वर्तमान ऐप $appLabel. $category"
    }
}
