package dev.mailflow.m3

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal data class EmojiGroup(val label: String, val emoji: List<Pair<String, String>>)

private fun group(label: String, vararg entries: String): EmojiGroup =
    EmojiGroup(label, entries.map { code -> val parts = code.split(' ', limit = 2); parts[0] to parts.getOrElse(1) { "" } })

internal val emojiGroups get() = listOf(
    group(tr("표정"), "😀 smile 행복", "😃 smile 웃음", "😄 smile", "😁 grin", "😆 laugh", "😅 sweat", "😂 joy 웃김",
        "🙂 slight smile", "🙃 upside down", "😉 wink 윙크", "😊 blush", "😇 halo", "🥰 love", "😍 heart eyes",
        "🤩 star eyes", "😘 kiss", "😗 kiss", "😚 kiss", "😙 kiss", "😋 yum", "😛 tongue", "😜 wink tongue",
        "🤪 crazy", "🤨 raised brow", "🧐 monocle", "🤓 nerd", "😎 cool", "🥳 party", "😏 smirk", "😒 unamused",
        "😞 sad", "😔 pensive", "😟 worried", "😕 confused", "🙁 frown", "😣 persevere", "😖 confounded", "😫 tired",
        "😩 weary", "🥺 pleading", "😢 cry", "😭 sob", "😤 triumph", "😠 angry", "😡 rage", "🤬 curse",
        "🤯 explode", "😳 flushed", "🥵 hot", "🥶 cold", "😱 scream", "😨 fearful", "😰 anxious", "😥 sad relieved",
        "😓 sweat", "🤗 hug", "🤭 hand over mouth", "🤫 shush", "🤔 thinking 생각", "😐 neutral", "😑 expressionless",
        "😶 no mouth", "😷 mask", "🤒 sick", "🤕 hurt", "🤢 nauseated", "🤮 vomit", "🤧 sneeze", "🥴 woozy",
        "😴 sleeping 잠", "🤤 drool", "😪 sleepy", "😵 dizzy", "🤐 zipper", "🥳 celebrate", "😈 devil", "👻 ghost"),
    group(tr("손짓"), "👍 thumbs up 좋아요", "👎 thumbs down", "👌 ok", "🤌 pinched", "🤏 pinch", "✌️ victory",
        "🤞 crossed fingers", "🤟 love you", "🤘 horns", "🤙 call me", "👈 point left", "👉 point right",
        "👆 point up", "👇 point down", "☝️ index up", "👋 wave 안녕", "🤚 raised back", "🖐️ hand",
        "✋ raised hand", "🖖 vulcan", "👏 clap 박수", "🙌 raising hands", "🤲 palms up", "🤝 handshake",
        "🙏 pray 감사", "✍️ writing", "💪 muscle", "🦾 mechanical arm", "👀 eyes", "👁️ eye"),
    group(tr("사람"), "👶 baby", "🧒 child", "👦 boy", "👧 girl", "🧑 person", "👨 man", "👩 woman", "🧓 older",
        "👴 old man", "👵 old woman", "🙍 frown person", "🙎 pout", "🙅 no gesture", "🙆 ok gesture",
        "💁 tipping hand", "🙋 raising hand", "🧏 deaf", "🙇 bow", "🤦 facepalm", "🤷 shrug", "👮 police",
        "🕵️ detective", "💂 guard", "👷 construction", "🤴 prince", "👸 princess", "👳 turban", "👲 cap",
        "🧕 headscarf", "🤵 tuxedo", "👰 veil", "🤰 pregnant", "🤱 nursing", "👼 angel", "🎅 santa",
        "🤶 mrs claus", "🦸 superhero", "🦹 supervillain", "🧙 mage", "🧚 fairy", "🧛 vampire", "🧜 merperson",
        "🧝 elf", "🧞 genie", "🧟 zombie", "🏃 run", "🚶 walk", "🧎 kneel", "🧍 stand"),
    group(tr("동물·자연"), "🐶 dog 강아지", "🐱 cat 고양이", "🐭 mouse", "🐹 hamster", "🐰 rabbit", "🦊 fox",
        "🐻 bear", "🐼 panda", "🐨 koala", "🐯 tiger", "🦁 lion", "🐮 cow", "🐷 pig", "🐸 frog",
        "🐵 monkey", "🙈 see no evil", "🙉 hear no evil", "🙊 speak no evil", "🐔 chicken", "🐧 penguin",
        "🐦 bird", "🐤 chick", "🦆 duck", "🦅 eagle", "🦉 owl", "🦇 bat", "🐺 wolf", "🐗 boar",
        "🐴 horse", "🦄 unicorn", "🐝 bee", "🐛 bug", "🦋 butterfly", "🐌 snail", "🐞 ladybug", "🐢 turtle",
        "🐍 snake", "🐙 octopus", "🦑 squid", "🦐 shrimp", "🦀 crab", "🐡 puffer", "🐠 fish", "🐟 fish",
        "🐬 dolphin", "🐳 whale", "🐋 whale", "🦈 shark", "🐊 crocodile", "🐅 tiger", "🐆 leopard",
        "🦓 zebra", "🦍 gorilla", "🐘 elephant", "🦏 rhino", "🐪 camel", "🦒 giraffe", "🐃 buffalo",
        "🌵 cactus", "🎄 tree", "🌲 evergreen", "🌳 tree", "🌴 palm", "🌱 seedling", "🌿 herb", "☘️ shamrock",
        "🍀 clover", "🍁 maple", "🍂 fallen leaf", "🍃 leaves", "🌷 tulip", "🌹 rose", "🌺 hibiscus",
        "🌸 cherry blossom", "🌼 blossom", "🌻 sunflower", "⭐ star 별", "🌟 glowing star", "✨ sparkles",
        "⚡ bolt", "🔥 fire 불", "🌈 rainbow", "☀️ sun", "⛅ cloud", "☁️ cloud", "🌧️ rain", "⛈️ storm",
        "❄️ snow", "⛄ snowman", "🌊 wave", "💧 droplet", "🌙 moon", "🌍 earth"),
    group(tr("음식"), "🍏 apple", "🍎 apple", "🍐 pear", "🍊 orange", "🍋 lemon", "🍌 banana", "🍉 watermelon",
        "🍇 grapes", "🍓 strawberry", "🫐 blueberry", "🍈 melon", "🍒 cherry", "🍑 peach", "🥭 mango",
        "🍍 pineapple", "🥥 coconut", "🥝 kiwi", "🍅 tomato", "🍆 eggplant", "🥑 avocado", "🥦 broccoli",
        "🥬 leafy", "🥒 cucumber", "🌶️ pepper", "🌽 corn", "🥕 carrot", "🧄 garlic", "🧅 onion",
        "🥔 potato", "🍠 sweet potato", "🥐 croissant", "🥯 bagel", "🍞 bread", "🥖 baguette", "🧀 cheese",
        "🥚 egg", "🍳 cooking", "🧈 butter", "🥞 pancake", "🧇 waffle", "🥓 bacon", "🍔 burger", "🍟 fries",
        "🍕 pizza", "🌭 hot dog", "🥪 sandwich", "🌮 taco", "🌯 burrito", "🥗 salad", "🍿 popcorn",
        "🍱 bento", "🍘 rice cracker", "🍙 rice ball", "🍚 rice", "🍛 curry", "🍜 noodles", "🍝 pasta",
        "🍣 sushi", "🍤 shrimp", "🍦 ice cream", "🍰 cake", "🎂 birthday", "🍫 chocolate", "🍬 candy",
        "🍭 lollipop", "🍩 donut", "🍪 cookie", "☕ coffee", "🍵 tea", "🧋 bubble tea", "🥤 cup",
        "🍺 beer", "🍻 cheers", "🍷 wine", "🥂 champagne"),
    group(tr("활동"), "⚽ soccer", "🏀 basketball", "🏈 football", "⚾ baseball", "🎾 tennis", "🏐 volleyball",
        "🏉 rugby", "🎱 billiards", "🏓 ping pong", "🏸 badminton", "🥅 goal", "⛳ golf", "🎣 fishing",
        "🎿 ski", "🛷 sled", "🥌 curling", "🎯 target", "🎲 game die", "🧩 puzzle", "🎨 art",
        "🎭 theater", "🎬 clapper", "🎤 microphone", "🎧 headphones", "🎼 score", "🎹 piano", "🥁 drum",
        "🎷 sax", "🎺 trumpet", "🎸 guitar", "🎻 violin", "🎮 game", "🕹️ joystick", "🏆 trophy",
        "🥇 medal", "🥈 medal", "🥉 medal", "🎁 gift 선물", "🎉 party", "🎊 confetti", "🎈 balloon"),
    group(tr("여행"), "🚗 car", "🚕 taxi", "🚌 bus", "🚎 trolley", "🏎️ race car", "🚓 police car", "🚑 ambulance",
        "🚒 fire truck", "🚐 van", "🛻 pickup", "🚚 truck", "🚛 lorry", "🚜 tractor", "🛴 scooter",
        "🚲 bike", "🛵 motorcycle", "🏍️ motorcycle", "🚨 siren", "🚔 police", "🚍 bus", "🚘 car",
        "🚖 taxi", "✈️ airplane 비행기", "🛫 departure", "🛬 arrival", "🪂 parachute", "🚀 rocket",
        "🚁 helicopter", "⛵ sailboat", "🚤 speedboat", "🛳️ ship", "⛴️ ferry", "🚢 ship", "⚓ anchor",
        "🚂 train", "🚆 train", "🚇 metro", "🚊 tram", "🚉 station", "🗺️ map", "🧭 compass",
        "🏔️ mountain", "⛰️ mountain", "🌋 volcano", "🏕️ camping", "🏖️ beach", "🏝️ island", "🏠 house",
        "🏢 office", "🏥 hospital", "🏦 bank", "🏨 hotel", "🏫 school", "🏭 factory", "🏰 castle"),
    group(tr("사물"), "⌚ watch", "📱 phone 휴대폰", "💻 laptop", "⌨️ keyboard", "🖥️ desktop", "🖨️ printer",
        "🖱️ mouse", "💾 disk", "💿 cd", "📀 dvd", "📷 camera", "📹 video", "🎥 movie camera", "📺 tv",
        "📻 radio", "⏰ alarm", "⏱️ stopwatch", "⏲️ timer", "🕰️ clock", "🔋 battery", "🔌 plug",
        "💡 bulb 아이디어", "🔦 flashlight", "🕯️ candle", "📔 notebook", "📕 book", "📗 book", "📘 book",
        "📙 book", "📚 books", "📓 notebook", "📒 ledger", "📃 page", "📜 scroll", "📄 page",
        "📰 newspaper", "🗞️ newspaper", "📑 bookmark tabs", "🔖 bookmark", "🏷️ label", "💰 money",
        "💴 yen", "💵 dollar", "💶 euro", "💷 pound", "💸 money wings", "💳 card", "🧾 receipt",
        "✉️ envelope 메일", "📧 email", "📨 incoming", "📩 envelope arrow", "📤 outbox", "📥 inbox",
        "📦 package", "📫 mailbox", "📮 postbox", "✏️ pencil", "✒️ pen", "🖋️ fountain pen", "🖊️ pen",
        "🖌️ brush", "🖍️ crayon", "📝 memo", "🔍 search", "🔎 search", "🔏 lock", "🔐 lock",
        "🔒 lock", "🔓 unlock", "🔑 key", "🗝️ key", "🔨 hammer", "🪓 axe", "⛏️ pick", "🛠️ tools",
        "🔧 wrench", "🔩 nut", "⚙️ gear", "🧰 toolbox", "🧲 magnet", "🧪 test tube", "🧫 petri",
        "🔬 microscope", "🔭 telescope", "💊 pill", "💉 syringe", "🩹 bandage", "🩺 stethoscope",
        "🚪 door", "🪑 chair", "🛏️ bed", "🛋️ couch", "🚿 shower", "🛁 bath", "🧹 broom", "🧺 basket",
        "🧻 roll", "🧼 soap", "🪥 toothbrush", "🛒 cart", "🎓 graduation", "📅 calendar", "📆 calendar",
        "📌 pin", "📍 pin", "📎 paperclip", "🖇️ clips", "📏 ruler", "📐 triangle", "✂️ scissors",
        "🗃️ file box", "🗄️ cabinet", "🗑️ wastebasket", "🔒 lock", "❤️ heart", "🧡 heart", "💛 heart",
        "💚 heart", "💙 heart", "💜 heart", "🖤 heart", "🤍 heart", "💔 broken", "❣️ heart exclamation",
        "💕 hearts", "💞 hearts", "💓 heart", "💗 heart", "💖 heart", "💘 heart", "💝 heart", "💯 hundred",
        "✅ check", "☑️ check box", "✔️ check", "❌ cross", "❎ cross", "⭕ circle", "🚫 prohibited",
        "⚠️ warning", "❗ exclamation", "❓ question", "‼️ double exclamation", "⁉️ question exclamation",
        "💬 speech", "💭 thought", "🔔 bell", "🔕 bell off", "🎵 note", "🎶 notes", "➡️ right arrow",
        "⬅️ left arrow", "⬆️ up arrow", "⬇️ down arrow", "↗️ arrow", "↘️ arrow", "🔄 repeat",
        "🔁 repeat", "🔀 shuffle", "▶️ play", "⏸️ pause", "⏹️ stop", "⏺️ record", "⏭️ next", "⏮️ previous")
)

internal fun emojiSearch(query: String): List<String> {
    val q = query.trim().lowercase()
    if (q.isEmpty()) return emojiGroups.flatMap { it.emoji.map(Pair<String, String>::first) }.distinct()
    return emojiGroups.flatMap { group ->
        group.emoji.mapNotNull { (symbol, words) ->
            val label = group.label.lowercase()
            if (words.lowercase().split(' ').any { it.isNotEmpty() && (it.contains(q) || q.contains(it)) } ||
                label.contains(q) || symbol == query.trim()) symbol else null
        }
    }.distinct()
}

@Composable
internal fun EmojiPickerDialog(onDismiss: () -> Unit, onPick: (String) -> Unit) {
    var query by remember { mutableStateOf("") }
    var groupIndex by remember { mutableIntStateOf(0) }
    val symbols = remember(query, groupIndex) {
        if (query.isBlank()) emojiGroups[groupIndex].emoji.map { it.first }
        else emojiSearch(query)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("이모지")) },
        text = {
            Column(Modifier.heightIn(max = 420.dp)) {
                OutlinedTextField(query, { query = it.take(40) }, Modifier.fillMaxWidth(),
                    singleLine = true, label = { Text(tr("이모지 검색")) })
                if (query.isBlank()) {
                    Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        emojiGroups.forEachIndexed { index, group ->
                            FilterChip(index == groupIndex, { groupIndex = index }, { Text(group.label) })
                        }
                    }
                }
                if (symbols.isEmpty()) {
                    Text(tr("검색 결과가 없습니다."), Modifier.padding(12.dp),
                        style = MaterialTheme.typography.bodyMedium)
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(48.dp),
                        modifier = Modifier.fillMaxWidth().heightIn(max = 300.dp)
                    ) {
                        items(symbols, key = { it }) { symbol ->
                            Box(Modifier.height(48.dp).clickable { onPick(symbol) },
                                contentAlignment = androidx.compose.ui.Alignment.Center) {
                                Text(symbol, fontSize = 26.sp, fontFamily = FontFamily.Default)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text(tr("닫기")) } }
    )
}
