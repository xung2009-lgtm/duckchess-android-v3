package com.duckchess.live.chess

import com.duckchess.live.engine.MoveQualityClassifier
import com.duckchess.live.model.EvalType
import com.duckchess.live.model.MoveCategory
import com.duckchess.live.model.MoveSuggestion
import kotlin.math.abs

data class OpeningEntry(val label: String, val key: String)

object OpeningBook {
    val WARNING_OPENING_KEYS: Set<String> = setOf("alien_gambit", "alien_gambit_nd2", "bongcloud", "dog_gambit")

    val WHITE_OPENINGS: List<OpeningEntry> = listOf(
        OpeningEntry("Không (Mặc định)", ""),
        OpeningEntry("Italian Game (1.e4 e5 2.Nf3 Nc6 3.Bc4)", "italian"),
        OpeningEntry("Ruy Lopez (1.e4 e5 2.Nf3 Nc6 3.Bb5)", "ruy_lopez"),
        OpeningEntry("Queen's Gambit (1.d4 d5 2.c4)", "queens_gambit"),
        OpeningEntry("London System (1.d4 ... 2.Bf4 3.e3)", "london"),
        OpeningEntry("English Opening (1.c4)", "english"),
        OpeningEntry("Vienna Game (1.e4 e5 2.Nc3)", "vienna"),
        OpeningEntry("Scotch Game (1.e4 e5 2.Nf3 Nc6 3.d4)", "scotch"),
        OpeningEntry("King's Gambit (1.e4 e5 2.f4)", "kings_gambit"),
        OpeningEntry("Evans Gambit (1.e4 e5 2.Nf3 Nc6 3.Bc4 Bc5 4.b4)", "evans_gambit"),
        OpeningEntry("Four Knights — Tứ Mã (1.e4 e5 2.Nf3 Nc6 3.Nc3 Nf6)", "four_knights"),
        OpeningEntry("Ponziani Opening (1.e4 e5 2.Nf3 Nc6 3.c3)", "ponziani"),
        OpeningEntry("Sicilian Alapin (1.e4 c5 2.c3)", "alapin"),
        OpeningEntry("Smith-Morra Gambit (1.e4 c5 2.d4 cxd4 3.c3)", "smith_morra"),
        OpeningEntry("Grand Prix Attack (1.e4 c5 2.Nc3 ... 3.f4)", "grand_prix"),
        OpeningEntry("Catalan Opening (1.d4 Nf6 2.c4 e6 3.g3)", "catalan"),
        OpeningEntry("Jobava London (1.d4 ... 2.Nc3 3.Bf4)", "jobava_london"),
        OpeningEntry("Trompowsky Attack (1.d4 Nf6 2.Bg5)", "trompowsky"),
        OpeningEntry("Réti Opening (1.Nf3 d5 2.c4)", "reti"),
        OpeningEntry("King's Indian Attack (1.Nf3 ... 2.g3 3.Bg2)", "kia"),
        OpeningEntry("Nimzo-Larsen Attack (1.b3)", "nimzo_larsen"),
        OpeningEntry("Colle System (1.d4 d5 2.Nf3 Nf6 3.e3)", "colle_system"),
        OpeningEntry("⚠ Alien Gambit — Bắt Buộc Thí Mã (Nc3 → Ng5 → Nxf7!!)", "alien_gambit"),
        OpeningEntry("⚠ Alien Gambit 3.Nd2 — Witty_Alien Cổ Điển (Nd2 → Ng5 → Nxf7!!)", "alien_gambit_nd2"),
        OpeningEntry("⚠ Bongcloud — Troll (1.e4 ... 2.Ke2)", "bongcloud"),
        OpeningEntry("⚠ Dog Gambit — Troll (1.c3 ... 2.Na3 3.Nc2)", "dog_gambit")
    )

    val BLACK_OPENINGS: List<OpeningEntry> = listOf(
        OpeningEntry("Không (Mặc định)", ""),
        OpeningEntry("Sicilian Defense (1.e4 c5)", "sicilian"),
        OpeningEntry("French Defense (1.e4 e6 2...d5)", "french"),
        OpeningEntry("Caro-Kann Defense (1.e4 c6 2...d5)", "caro_kann"),
        OpeningEntry("King's Indian Defense (1...Nf6 2...g6 3...Bg7)", "kings_indian"),
        OpeningEntry("Queen's Gambit Declined (1.d4 d5 2...e6)", "queens_gambit_declined"),
        OpeningEntry("Scandinavian Defense (1.e4 d5)", "scandinavian"),
        OpeningEntry("Pirc Defense (1...d6 2...Nf6 3...g6)", "pirc"),
        OpeningEntry("Sicilian Najdorf (1.e4 c5 ... 5...a6)", "sicilian_najdorf"),
        OpeningEntry("Sicilian Dragon — Con Rồng (1.e4 c5 ... 5...g6)", "sicilian_dragon"),
        OpeningEntry("Accelerated Dragon — Con Rồng Nhanh (1.e4 c5 2.Nf3 Nc6 3.d4 cxd4 4.Nxd4 g6)", "accelerated_dragon"),
        OpeningEntry("Petrov — Phòng thủ Nga (1.e4 e5 2.Nf3 Nf6)", "petrov"),
        OpeningEntry("Philidor Defense (1.e4 e5 2.Nf3 d6)", "philidor"),
        OpeningEntry("Stafford Gambit (1.e4 e5 2.Nf3 Nf6 3.Nxe5 Nc6)", "stafford"),
        OpeningEntry("Alekhine Defense (1.e4 Nf6)", "alekhine"),
        OpeningEntry("Modern Defense (1.e4 g6 2.d4 Bg7)", "modern"),
        OpeningEntry("Slav Defense (1.d4 d5 2.c4 c6)", "slav"),
        OpeningEntry("Queen's Gambit Accepted (1.d4 d5 2.c4 dxc4)", "queens_gambit_accepted"),
        OpeningEntry("Nimzo-Indian Defense (1.d4 Nf6 2.c4 e6 3.Nc3 Bb4)", "nimzo_indian"),
        OpeningEntry("Grünfeld Defense (1.d4 Nf6 2.c4 g6 3.Nc3 d5)", "grunfeld"),
        OpeningEntry("Dutch Defense — Phòng thủ Hà Lan (1.d4 f5)", "dutch"),
        OpeningEntry("Budapest Gambit (1.d4 Nf6 2.c4 e5)", "budapest")
    )

    private val bongcloudReplies = listOf("e7e5", "c7c5", "e7e6", "c7c6", "d7d5", "g8f6", "b8c6", "g7g6", "d7d6")
    private val dogReplies = listOf("e7e5", "d7d5", "c7c5", "e7e6", "c7c6", "g8f6", "g7g6", "d7d6", "b8c6")

    private val alienCaroNc3Prefix = listOf(
        "e2e4", "c7c6", "d2d4", "d7d5", "b1c3", "d5e4", "c3e4", "g8f6", "e4g5", "h7h6", "g5f7", "e8f7", "g1f3"
    )
    private val alienCaroNd2Prefix = listOf(
        "e2e4", "c7c6", "d2d4", "d7d5", "b1d2", "d5e4", "d2e4", "g8f6", "e4g5", "h7h6", "g5f7", "e8f7", "g1f3"
    )

    // Core post-7.Nf3 Caro-Kann theory & Witty_Alien traps (shared across 3.Nc3 & 3.Nd2 via exact transposition)
    private val alienMainCaroPostNf3Lines: List<List<String>> = listOf(
        // 1. Witty_Alien's signature 7...e6 8.Bc4 + 13.Rxe6!! Immortal line (must stay #1 for test & user signature)
        listOf("e7e6", "f1c4", "c6c5", "f3e5", "f7g8", "e1g1", "b8c6", "e5g6", "c5d4", "f1e1", "f8d6", "e1e6", "c8e6", "c4e6", "g8h7", "d1d3"),
        listOf("e7e6", "f1c4", "c6c5", "f3e5", "f7e7", "e5g6", "e7e8", "g6h8"), // 9...Ke7?? 10.Ng6+ wins Rook
        listOf("e7e6", "f1c4", "c6c5", "f3e5", "f7e8", "e1g1", "b8c6", "e5g6", "h8h7", "f1e1"),
        listOf("e7e6", "f1c4", "c6c5", "f3e5", "f7g8", "e1g1", "c5d4", "e5g6", "h8h7", "d1d3", "b8c6", "f1e1"),
        listOf("e7e6", "f1c4", "c6c5", "f3e5", "f7g8", "e1g1", "b8c6", "e5g6", "h8h7", "f1e1", "f8d6", "c1f4"),
        listOf("e7e6", "f1c4", "c6c5", "f3e5", "f7g8", "e1g1", "b8c6", "e5g6", "g8h7", "g6h8", "h7h8", "c4d3"),
        listOf("e7e6", "f1c4", "c6c5", "f3e5", "f7g8", "e1g1", "f8d6", "d1e2", "b8c6", "e5g6"),
        listOf("e7e6", "f1c4", "c6c5", "f3e5", "f7g8", "e1g1", "d8d6", "c2c3", "b8c6", "c1f4"),
        listOf("e7e6", "f1c4", "c6c5", "f3e5", "f7g8", "e1g1", "b8c6", "e5g6", "c5d4", "f1e1", "h8h7", "c4e6", "c8e6", "e1e6", "f8e7", "g6e7"),
        listOf("e7e6", "f1c4", "c6c5", "f3e5", "f7g8", "e1g1", "b8c6", "e5g6", "c5d4", "f1e1", "f8d6", "e1e6", "d6e7", "e6e7", "f6d5", "e7e1"),
        listOf("e7e6", "f1c4", "c6c5", "f3e5", "f7g8", "e1g1", "b8c6", "e5g6", "c5d4", "f1e1", "f8d6", "e1e6", "c8e6", "c4e6", "g8h7", "d1d3", "d8e8", "g6f8"),
        listOf("e7e6", "f1c4", "f8d6", "e1g1", "h8e8", "f3e5", "f7g8", "f1e1", "b8d7", "c1f4"),
        listOf("e7e6", "f1c4", "f8d6", "e1g1", "f7g8", "f3e5", "b8d7", "f1e1", "d7f8", "c4d3"),
        listOf("e7e6", "f1c4", "b8d7", "e1g1", "f8d6", "f1e1", "h8e8", "f3e5", "f7g8", "c1f4"),
        listOf("e7e6", "f1c4", "b8d7", "e1g1", "d7b6", "c4b3", "f8d6", "f1e1", "h8e8", "f3e5"),
        listOf("e7e6", "f1c4", "f6d5", "f3e5", "f7g8", "d1h5", "d8f6", "e1g1", "b8d7", "f2f4"),
        listOf("e7e6", "f1c4", "f6d5", "f3e5", "f7e7", "e5g6", "e7d7", "g6h8"),
        listOf("e7e6", "f1c4", "f8e7", "f3e5", "f7g8", "e5g6", "h8h7", "d1e2"),
        listOf("e7e6", "f1c4", "f8e7", "f3e5", "f7e8", "e5g6", "h8h7", "c4d3"),
        listOf("e7e6", "f1c4", "b7b5", "c4b3", "c6c5", "f3e5", "f7g8", "e1g1", "b8c6", "e5g6"),
        listOf("e7e6", "f1c4", "b7b5", "c4b3", "f8d6", "e1g1", "h8e8", "f3e5", "f7g8", "d1d3"),
        listOf("e7e6", "f1c4", "f7g8", "e1g1", "f6d5", "f3e5", "d8f6", "c1e3", "b8d7", "f2f4"),
        listOf("e7e6", "f1c4", "f7e7", "f3e5", "b8d7", "e5g6", "e7e8", "g6h8"),
        listOf("e7e6", "f1c4", "f7e7", "f3e5", "d8e8", "e1g1", "b8d7", "d1d3", "d7e5", "d4e5"),
        listOf("e7e6", "f1c4", "f7e8", "e1g1", "f8d6", "f1e1", "b8d7", "f3e5", "d7f8"),
        listOf("e7e6", "f1c4", "d8d6", "e1g1", "f8e7", "f3e5", "f7g8", "d1d3"),
        listOf("e7e6", "f1c4", "f8b4", "c2c3", "b4d6", "e1g1", "b8d7", "f1e1", "h8e8", "f3e5"),
        listOf("e7e6", "f1c4", "d8a5", "c1d2", "a5b6", "f3e5", "f7g8", "e1g1"),
        listOf("e7e6", "f1c4", "g7g6", "f3e5", "f7g7", "d1d3", "d8e8", "d3h3"),
        listOf("e7e6", "f1c4", "g7g5", "f3e5", "f7g8", "d1d3", "h8h7", "d3g6", "h7g7", "c4e6"),

        // 2. #1 Online Blunder Trap: 7...Bg4?? -> 8.Ne5+! (wins Bishop + keeps exposed King under fire)
        listOf("c8g4", "f3e5", "f7g8", "e5g4", "f6g4", "d1g4", "e7e6", "g4e6", "g8h7", "f1d3"),
        listOf("c8g4", "f3e5", "f7g8", "e5g4", "f6g4", "d1g4", "d8d7", "f1c4", "e7e6", "c4e6"),
        listOf("c8g4", "f3e5", "f7g8", "e5g4", "f6g4", "d1g4", "d8d5", "g4c8", "g8h7", "c8b7"),
        listOf("c8g4", "f3e5", "f7g8", "e5g4", "f6g4", "d1g4", "b8d7", "f1c4", "g8h7", "c4d3"),
        listOf("c8g4", "f3e5", "f7e8", "e5g4", "f6g4", "d1g4", "d8d7", "g4g6", "e8d8", "c1f4"),
        listOf("c8g4", "f3e5", "f7e8", "e5g4", "f6g4", "d1g4", "e7e6", "g4e6", "d8e7", "f1c4"),
        listOf("c8g4", "f3e5", "f7e8", "e5g4", "b8d7", "f1d3", "d8c7", "g4e3", "e8f7", "e1g1"),
        listOf("c8g4", "f3e5", "f7e6", "f1c4", "f6d5", "d1g4", "e6d6", "e5f7", "d6c7", "f7d8"),
        listOf("c8g4", "f3e5", "f7e6", "f1c4", "e6f5", "c4d3", "f6e4", "d1g4"),

        // 3. 7...Bf5 Active Bishop (FULL canonical 8.Ne5+! & 8...Ke6?? 9.Bc4+! Nd5 10.Qe2!! -> 11.g4! Bh7 12.Nxc6+!)
        listOf("c8f5", "f3e5", "f7e6", "f1c4", "f6d5", "d1e2", "d8e8", "g2g4", "f5h7", "e5c6", "e6d7", "c6e5", "d7c7", "c4d5", "e7e6", "d5f3"),
        listOf("c8f5", "f3e5", "f7e6", "f1c4", "f6d5", "d1e2", "d8e8", "g2g4", "f5h7", "e5c6", "e6f6", "e2e5", "f6f7", "c4d5", "e7e6", "d5f3"),
        listOf("c8f5", "f3e5", "f7e6", "f1c4", "f6d5", "d1e2", "e6d6", "e5f7", "d6c7", "f7d8"),
        listOf("c8f5", "f3e5", "f7e6", "f1c4", "f6d5", "d1e2", "b8d7", "e5c6", "e6f7", "c6d8"),
        listOf("c8f5", "f3e5", "f7e6", "f1c4", "f6d5", "d1e2", "f5h7", "e5c6", "e6d7", "c6d8"),
        listOf("c8f5", "f3e5", "f7e6", "f1c4", "f6d5", "d1e2", "f5g6", "e5g6", "e6f7", "g6h8"),
        listOf("c8f5", "f3e5", "f7e6", "f1c4", "f6d5", "d1e2", "b7b5", "c4d5", "d8d5", "e5c6", "e6d7", "c6e5"),
        listOf("c8f5", "f3e5", "f7e6", "f1c4", "f6d5", "d1e2", "g7g5", "g2g4", "f5h7", "e5c6", "e6d7", "c6e5"),
        listOf("c8f5", "f3e5", "f7e6", "f1c4", "e6d6", "e5f7", "d6c7", "f7d8"),
        listOf("c8f5", "f3e5", "f7g8", "f1c4", "e7e6", "g2g4", "f5e4", "c4e6", "g8h7", "g4g5", "e4h1", "d1d3", "g7g6", "e5g6"),
        listOf("c8f5", "f3e5", "f7g8", "f1c4", "e7e6", "g2g4", "f5h7", "c4e6"),
        listOf("c8f5", "f3e5", "f7g8", "f1c4", "e7e6", "g2g4", "f5g6", "c4e6", "g8h7", "e5g6", "h7g6", "d1d3", "f6e4", "d3e4", "g6f6", "e4f5"),
        listOf("c8f5", "f3e5", "f7g8", "f1c4", "e7e6", "g2g4", "f6g4", "e5g4", "d8h4", "g4e3", "f5e4", "h1g1"),
        listOf("c8f5", "f3e5", "f7g8", "f1c4", "e7e6", "g2g4", "f6d5", "g4f5", "d8h4", "d1g4"),
        listOf("c8f5", "f3e5", "f7g8", "f1c4", "g8h7", "e5f7", "d8c8", "f7h8", "h7h8", "e1g1"),
        listOf("c8f5", "f3e5", "f7g8", "f1c4", "g8h7", "e5f7", "d8e8", "f7h8", "h7h8", "e1g1"),
        listOf("c8f5", "f3e5", "f7g8", "f1c4", "f6d5", "e1g1", "e7e6", "d1h5", "d8f6", "g2g4", "f5h7"),
        listOf("c8f5", "f3e5", "f7g8", "f1c4", "f6d5", "e1g1", "b8d7", "d1f3", "e7e6", "c4d5"),
        listOf("c8f5", "f3e5", "f7e8", "f1c4", "e7e6", "g2g4", "f5h7", "c4e6", "f8b4", "c2c3", "d8e7"),
        listOf("c8f5", "f3e5", "f7e8", "f1c4", "f6d5", "d1h5", "g7g6", "e5g6", "f5g6", "h5g6", "e8d7", "e1g1"),

        // 4. 7...Qd5?! QUEEN TRAP: 8.Bc4!! (Qxc4?? 9.Ne5+! wins Queen! Note: Qd5 is pinned to Kf7)
        listOf("d8d5", "f1c4", "d5c4", "f3e5", "f7g8", "e5c4"),
        listOf("d8d5", "f1c4", "d5c4", "f3e5", "f7e8", "e5c4"),
        listOf("d8d5", "f1c4", "d5c4", "f3e5", "f7e6", "e5c4"),
        listOf("d8d5", "f1c4", "d5e6", "f3e5", "f7e8", "c4e6"),
        listOf("d8d5", "f1c4", "e7e6", "c4d5", "e6d5", "f3e5", "f7g8", "e1g1"),
        listOf("d8d5", "f1c4", "c8e6", "c4d5", "e6d5", "f3e5", "f7g8", "e1g1"),
        listOf("d8d5", "f1c4", "f7e8", "c4d5", "f6d5", "e1g1"),
        listOf("d8d5", "f1c4", "f7g8", "c4d5", "f6d5", "e1g1"),
        listOf("d8d5", "f1c4", "f7e6", "d1e2", "e6d6", "c4d5"),
        listOf("d8d5", "f1c4", "f7g6", "d1d3", "g6h5", "c4d5"),
        listOf("d8d5", "f1c4", "b8d7", "c4d5", "c6d5", "e1g1", "e7e6", "c1f4"),
        listOf("d8d5", "f1c4", "c8f5", "f3e5", "f7e8", "c4d5"),
        listOf("d8d5", "f1c4", "c8g4", "f3e5", "f7e8", "c4d5"),
        listOf("d8d5", "f1c4", "c8d7", "f3e5", "f7e8", "c4d5"),
        listOf("d8d5", "f1c4", "g7g5", "f3e5", "f7e8", "c4d5"),

        // 5. 7...c5! Engine Counterstrike -> 8.Bc4+ (8...e6 transposes into line 1's e6+c5 tree!) + ALL non-e6 replies
        listOf("c6c5", "f1c4", "f7e8", "f3e5", "c5d4", "c4f7"),
        listOf("c6c5", "f1c4", "f6d5", "f3e5", "f7g8", "e1g1", "c5d4", "e5g6", "h8h7", "d1f3"),
        listOf("c6c5", "f1c4", "c8e6", "f3e5", "f7e8", "c4e6"),
        listOf("c6c5", "f1c4", "f7g6", "f3e5", "g6h7", "d1d3", "g7g6", "d3g6"),
        listOf("c6c5", "f1c4", "f7g6", "f3e5", "g6h7", "d1d3", "c8f5", "d3f5", "g7g6", "f5g6"),
        listOf("c6c5", "f1c4", "d8d5", "f3e5", "f7e8", "c4d5"),

        // 6. 7...Nbd7 Turtle / Cocoon Trap -> 8.Bd3! e6 9.O-O Bd6 10.Re1! (no hanging Qh5/Bxh6)
        listOf("b8d7", "f1d3", "e7e6", "e1g1", "f8d6", "f1e1", "h8e8", "f3e5", "f7g8", "c2c4", "d6e5", "d4e5", "f6h7", "d1h5", "d7f8", "d3h7"),
        listOf("b8d7", "f1d3", "e7e6", "e1g1", "f8d6", "f1e1", "h8f8", "f3e5", "f7g8", "c2c4", "d6e5", "d4e5", "f6d5", "d1h5", "d8e8", "d3g6", "e8e7", "c1h6"),
        listOf("b8d7", "f1d3", "e7e6", "e1g1", "f8d6", "f1e1", "c6c5", "f3e5", "f7g8", "d3g6", "c5d4", "e5f7", "d8e7", "f7h8"),
        listOf("b8d7", "f1d3", "e7e6", "e1g1", "f8d6", "f1e1", "d7b6", "f3e5", "f7g8", "c2c4", "d6e5", "d4e5", "f6d7", "d1g4"),
        listOf("b8d7", "f1d3", "f7g8", "e1g1", "e7e6", "f1e1", "f8d6", "f3e5"),
        listOf("b8d7", "f1d3", "d8a5", "c1d2", "a5d5", "d1e2", "e7e6", "c2c4"),

        // 7. Other 7th-move Black defenses: 7...Kg8, 7...Ke8, 7...Ke6, 7...Be6, 7...Qb6, 7...g6, 7...g5
        listOf("f7g8", "f1c4", "e7e6", "e1g1", "f6d5", "f3e5", "d8f6", "c1e3", "b8d7", "f2f4"),
        listOf("f7g8", "f1c4", "f6d5", "f3e5", "e7e6", "d1h5", "d8f6", "e1g1", "b8d7", "f2f4"),
        listOf("f7g8", "f1c4", "g8h7", "d1d3", "g7g6", "f3e5", "c8f5", "e5g6", "f5g6", "c4g8"),
        listOf("f7e8", "f3e5", "b8d7", "f1d3", "d7e5", "d4e5", "f6g4", "d3g6"),
        listOf("f7e8", "f3e5", "e7e6", "f1d3", "f8d6", "d3g6", "e8e7", "e1g1"),
        listOf("f7e8", "f3e5", "c8e6", "f1d3", "b8d7", "e1g1", "d7e5", "d4e5"),
        listOf("f7e6", "f1c4", "f6d5", "d1e2", "e6d6", "f3e5", "d6c7", "e5f7"),
        listOf("f7e6", "f1c4", "e6f5", "f3h4", "f5e4", "d1d3"),
        listOf("f7e6", "f1c4", "e6d6", "c1f4", "d6d7", "f3e5"),
        listOf("c8e6", "f1d3", "b8d7", "e1g1", "f7g8", "c2c4", "e6f7", "f3e5"),
        listOf("d8b6", "f1c4", "e7e6", "f3e5", "f7g8", "e1g1", "b8d7", "e5g6"),
        listOf("g7g6", "f3e5", "f7g7", "f1c4", "e7e6", "d1d3", "d8e8", "d3g3"),
        listOf("g7g5", "f3e5", "f7g8", "f1c4", "e7e6", "d1d3", "h8h7", "d3g6", "h7g7", "c4e6")
    )

    // 4th/5th-move Caro-Kann deviations common to both 3.Nc3 & 3.Nd2
    private val alienCaroSharedDevNc3: List<List<String>> = listOf(
        // 5th/6th-move deviations after 4...Nf6 5.Ng5 -> ALWAYS 6.Nxf7!! (plus 6...declines if Black refuses Kxf7!)
        listOf("e2e4", "c7c6", "d2d4", "d7d5", "b1c3", "d5e4", "c3e4", "g8f6", "e4g5", "h7h6", "g5f7", "d8d5", "f7h8"),
        listOf("e2e4", "c7c6", "d2d4", "d7d5", "b1c3", "d5e4", "c3e4", "g8f6", "e4g5", "h7h6", "g5f7", "d8c7", "f7h8"),
        listOf("e2e4", "c7c6", "d2d4", "d7d5", "b1c3", "d5e4", "c3e4", "g8f6", "e4g5", "h7h6", "g5f7", "d8b6", "f7h8"),
        listOf("e2e4", "c7c6", "d2d4", "d7d5", "b1c3", "d5e4", "c3e4", "g8f6", "e4g5", "h7h6", "g5f7", "d8d7", "f7h8"),
        listOf("e2e4", "c7c6", "d2d4", "d7d5", "b1c3", "d5e4", "c3e4", "g8f6", "e4g5", "h7h6", "g5f7", "d8a5", "c1d2", "a5d5", "f7h8"),
        listOf("e2e4", "c7c6", "d2d4", "d7d5", "b1c3", "d5e4", "c3e4", "g8f6", "e4g5", "h7h6", "g5f7", "c8g4", "f7d8"),
        listOf("e2e4", "c7c6", "d2d4", "d7d5", "b1c3", "d5e4", "c3e4", "g8f6", "e4g5", "h7h6", "g5f7", "c8e6", "f7d8"),
        listOf("e2e4", "c7c6", "d2d4", "d7d5", "b1c3", "d5e4", "c3e4", "g8f6", "e4g5", "h7h6", "g5f7", "c8f5", "f7d8"),
        listOf("e2e4", "c7c6", "d2d4", "d7d5", "b1c3", "d5e4", "c3e4", "g8f6", "e4g5", "h7h6", "g5f7", "e7e6", "f7d8"),
        listOf("e2e4", "c7c6", "d2d4", "d7d5", "b1c3", "d5e4", "c3e4", "g8f6", "e4g5", "c8f5", "g5f7", "e8f7", "g1f3", "b8d7", "f1c4", "e7e6", "e1g1"),
        listOf("e2e4", "c7c6", "d2d4", "d7d5", "b1c3", "d5e4", "c3e4", "g8f6", "e4g5", "c8g4", "g5f7", "g4d1", "f7d8", "e8d8", "e1d1"),
        listOf("e2e4", "c7c6", "d2d4", "d7d5", "b1c3", "d5e4", "c3e4", "g8f6", "e4g5", "c8g4", "g5f7", "e8f7", "g1f3"),
        listOf("e2e4", "c7c6", "d2d4", "d7d5", "b1c3", "d5e4", "c3e4", "g8f6", "e4g5", "e7e6", "g5f7", "e8f7", "g1f3", "f8d6", "f1d3", "h8e8", "f3e5", "f7g8", "e1g1"),
        listOf("e2e4", "c7c6", "d2d4", "d7d5", "b1c3", "d5e4", "c3e4", "g8f6", "e4g5", "b8d7", "f1c4", "e7e6", "d1e2"),
        listOf("e2e4", "c7c6", "d2d4", "d7d5", "b1c3", "d5e4", "c3e4", "g8f6", "e4g5", "g7g6", "g5f7", "e8f7", "f1c4", "f7g7", "g1f3"),
        listOf("e2e4", "c7c6", "d2d4", "d7d5", "b1c3", "d5e4", "c3e4", "g8f6", "e4g5", "c6c5", "g5f7", "e8f7", "f1c4", "e7e6", "g1f3"),
        listOf("e2e4", "c7c6", "d2d4", "d7d5", "b1c3", "d5e4", "c3e4", "g8f6", "e4g5", "d8d5", "g1f3", "h7h6", "g5f7", "d5f7", "f3e5"),
        listOf("e2e4", "c7c6", "d2d4", "d7d5", "b1c3", "d5e4", "c3e4", "g8f6", "e4g5", "d8a5", "c1d2", "a5d5", "g1f3", "c8g4", "f1e2"),
        listOf("e2e4", "c7c6", "d2d4", "d7d5", "b1c3", "d5e4", "c3e4", "g8f6", "e4g5", "d8a5", "c1d2", "h7h6", "g5f7", "e8f7", "f1c4", "e7e6", "g1f3"),

        // 4...Bf5 Classical Caro-Kann -> 5.Ng5! (5...Bg6 6.h4!! avoids 6.Nxf7 Bxf7 blunder!)
        listOf("e2e4", "c7c6", "d2d4", "d7d5", "b1c3", "d5e4", "c3e4", "c8f5", "e4g5", "h7h6", "g5f7", "e8f7", "g1f3", "b8d7", "f1c4", "e7e6", "e1g1"),
        listOf("e2e4", "c7c6", "d2d4", "d7d5", "b1c3", "d5e4", "c3e4", "c8f5", "e4g5", "h7h6", "g5f7", "e8f7", "g1f3", "g8f6", "f3e5", "f7g8", "f1c4", "e7e6", "g2g4"),
        listOf("e2e4", "c7c6", "d2d4", "d7d5", "b1c3", "d5e4", "c3e4", "c8f5", "e4g5", "g8f6", "g5f7", "e8f7", "g1f3", "e7e6", "f3e5", "f7g8", "f1c4", "b8d7", "d1f3"),
        listOf("e2e4", "c7c6", "d2d4", "d7d5", "b1c3", "d5e4", "c3e4", "c8f5", "e4g5", "e7e6", "g5f7", "e8f7", "g1f3", "g8f6", "f3e5", "f7g8", "f1c4"),
        listOf("e2e4", "c7c6", "d2d4", "d7d5", "b1c3", "d5e4", "c3e4", "c8f5", "e4g5", "b8d7", "g5f7", "e8f7", "f1c4", "e7e6", "g1f3", "d7b6", "c4b3"),
        listOf("e2e4", "c7c6", "d2d4", "d7d5", "b1c3", "d5e4", "c3e4", "c8f5", "e4g5", "f5g6", "h2h4", "h7h6", "g5e6", "f7e6", "f1d3", "g6f7", "g1f3"),
        listOf("e2e4", "c7c6", "d2d4", "d7d5", "b1c3", "d5e4", "c3e4", "c8f5", "e4g5", "f5g6", "h2h4", "g8f6", "h4h5", "g6f5", "f1d3", "f5d3", "d1d3"),
        listOf("e2e4", "c7c6", "d2d4", "d7d5", "b1c3", "d5e4", "c3e4", "c8f5", "e4g5", "f5g6", "h2h4", "e7e6", "h4h5", "g6f5", "g2g4", "f5c2", "d1c2"),
        listOf("e2e4", "c7c6", "d2d4", "d7d5", "b1c3", "d5e4", "c3e4", "c8f5", "e4g5", "f5g6", "h2h4", "e7e6", "h4h5", "g6f5", "f1d3", "f5d3", "d1d3"),

        // 4...Nd7 Karpov Caro-Kann -> 5.Ng5! (5...h6?? 6.Ne6!! / 5...Ngf6 6.Bc4 e6 7.Qe2! mating traps!)
        listOf("e2e4", "c7c6", "d2d4", "d7d5", "b1c3", "d5e4", "c3e4", "b8d7", "e4g5", "g8f6", "f1c4", "e7e6", "d1e2", "h7h6", "g5f7", "e8f7", "e2e6", "f7g6", "c4d3", "g6h5", "e6h3"),
        listOf("e2e4", "c7c6", "d2d4", "d7d5", "b1c3", "d5e4", "c3e4", "b8d7", "e4g5", "g8f6", "f1c4", "e7e6", "d1e2", "f8e7", "g5f7", "e8f7", "e2e6", "f7f8", "e6f7"),
        listOf("e2e4", "c7c6", "d2d4", "d7d5", "b1c3", "d5e4", "c3e4", "b8d7", "e4g5", "g8f6", "f1c4", "e7e6", "d1e2", "d7b6", "c4b3", "h7h6", "g5f3", "c6c5", "d4c5", "f8c5", "f3e5"),
        listOf("e2e4", "c7c6", "d2d4", "d7d5", "b1c3", "d5e4", "c3e4", "b8d7", "e4g5", "h7h6", "g5e6", "f7e6", "d1h5", "g7g6", "h5g6"),
        listOf("e2e4", "c7c6", "d2d4", "d7d5", "b1c3", "d5e4", "c3e4", "b8d7", "e4g5", "h7h6", "g5e6", "d8b6", "e6f8", "d7f8", "g1f3"),
        listOf("e2e4", "c7c6", "d2d4", "d7d5", "b1c3", "d5e4", "c3e4", "b8d7", "e4g5", "e7e6", "f1d3", "g8f6", "d1e2", "f8d6", "g1f3"),

        // 3rd-move Caro-Kann deviations safe for both Nc3 & Nd2
        listOf("e2e4", "c7c6", "d2d4", "d7d5", "b1c3", "e7e6", "g1f3", "d5e4", "c3e4"),
        listOf("e2e4", "c7c6", "d2d4", "d7d5", "b1c3", "g7g6", "g1f3", "f8g7", "h2h3")
    )

    private val alienCaro3rdMoveNc3Only: List<List<String>> = listOf(
        listOf("e2e4", "c7c6", "d2d4", "d7d5", "b1c3", "g8f6", "c1g5", "d5e4", "c3e4", "f6e4"),
        listOf("e2e4", "c7c6", "d2d4", "g8f6", "b1c3", "d7d5", "c1g5", "d5e4", "c3e4")
    )

    private val alienCaro3rdMoveNd2Only: List<List<String>> = listOf(
        listOf("e2e4", "c7c6", "d2d4", "d7d5", "b1d2", "g8f6", "e4e5", "f6d7", "f1d3", "c6c5", "c2c3", "b8c6", "g1e2"),
        listOf("e2e4", "c7c6", "d2d4", "d7d5", "b1d2", "d5e4", "d2e4", "b8d7", "e4g5", "g8f6", "f1c4", "e7e6", "d1e2")
    )

    private val alienOtherOpeningsLines: List<List<String>> = listOf(
        // French Defense (1...e6) -> French Alien Gambit Nxf7!! + traps
        listOf("e2e4", "e7e6", "d2d4", "d7d5", "b1c3", "d5e4", "c3e4", "g8f6", "e4g5", "h7h6", "g5f7", "e8f7", "g1f3", "f8d6", "f1d3", "h8e8", "f3e5", "f7g8", "e1g1"),
        listOf("e2e4", "e7e6", "d2d4", "d7d5", "b1c3", "d5e4", "c3e4", "g8f6", "e4g5", "h7h6", "g5f7", "e8f7", "g1f3", "c7c5", "f1c4", "b8c6", "e1g1", "c5d4", "f1e1"),
        listOf("e2e4", "e7e6", "d2d4", "d7d5", "b1c3", "d5e4", "c3e4", "g8f6", "e4g5", "h7h6", "g5f7", "e8f7", "g1f3", "f7g8", "f1c4", "f8d6", "e1g1"),
        listOf("e2e4", "e7e6", "d2d4", "d7d5", "b1c3", "d5e4", "c3e4", "g8f6", "e4g5", "h7h6", "g5f7", "e8f7", "g1f3", "f7e8", "f3e5", "f8d6", "f1d3"),
        listOf("e2e4", "e7e6", "d2d4", "d7d5", "b1c3", "d5e4", "c3e4", "g8f6", "e4g5", "h7h6", "g5f7", "e8f7", "g1f3", "b8d7", "f1d3", "f8d6", "e1g1"),
        listOf("e2e4", "e7e6", "d2d4", "d7d5", "b1c3", "d5e4", "c3e4", "b8d7", "e4g5", "g8f6", "f1c4", "f8e7", "d1e2"),
        listOf("e2e4", "e7e6", "d2d4", "d7d5", "b1c3", "g8f6", "e4e5", "f6d7", "g1f3", "c7c5", "d4c5", "b8c6", "c1f4"),
        listOf("e2e4", "e7e6", "d2d4", "d7d5", "b1c3", "f8b4", "g1f3", "d5e4", "f3g5", "g8f6", "g5f7", "e8f7", "f1c4"),
        listOf("e2e4", "e7e6", "d2d4", "d7d5", "b1c3", "f8b4", "g1f3", "g8f6", "f3g5", "h7h6", "g5f7", "e8f7", "f1d3"),

        // Open Game (1...e5) -> Fried Liver / Lolli / Cochrane / Italian Alien Nxf7!!
        listOf("e2e4", "e7e5", "g1f3", "b8c6", "f1c4", "g8f6", "f3g5", "d7d5", "e4d5", "f6d5", "g5f7", "e8f7", "d1f3", "f7e6", "b1c3", "c6b4", "f3e4", "c7c6", "a2a3", "b4a6", "d2d4"),
        listOf("e2e4", "e7e5", "g1f3", "b8c6", "f1c4", "g8f6", "f3g5", "d7d5", "e4d5", "f6d5", "g5f7", "e8f7", "d1f3", "f7e6", "b1c3", "c6e7", "d2d4"),
        listOf("e2e4", "e7e5", "g1f3", "b8c6", "f1c4", "g8f6", "f3g5", "d7d5", "e4d5", "c6a5", "g5f7", "e8f7", "c4b3", "a5b3", "a2b3"),
        listOf("e2e4", "e7e5", "g1f3", "b8c6", "f1c4", "g8f6", "f3g5", "f8c5", "g5f7", "c5f2", "e1f2", "f6e4", "f2g1", "d8h4", "g2g3", "e4g3", "f7h8"),
        listOf("e2e4", "e7e5", "g1f3", "b8c6", "f1c4", "g8f6", "f3g5", "h7h6", "g5f7", "d8e7", "f7h8"),
        listOf("e2e4", "e7e5", "g1f3", "b8c6", "f1c4", "f8c5", "d2d3", "g8f6", "f3g5", "e8g8", "g5f7", "f8f7", "c4f7", "g8f7"),
        listOf("e2e4", "e7e5", "g1f3", "b8c6", "f1c4", "f8c5", "d2d3", "d7d6", "f3g5", "g8h6", "g5f7", "h6f7", "c4f7", "e8f7"),
        listOf("e2e4", "e7e5", "g1f3", "g8f6", "f3e5", "d7d6", "e5f7", "e8f7", "f1c4", "c8e6", "c4e6", "f7e6", "d2d4", "d6d5", "e1g1"),
        listOf("e2e4", "e7e5", "g1f3", "g8f6", "f3e5", "b8c6", "e5f7", "e8f7", "f1c4"),
        listOf("e2e4", "e7e5", "g1f3", "g8f6", "f3e5", "f6e4", "e5f7", "d8e7", "f7h8"),
        listOf("e2e4", "e7e5", "g1f3", "d7d6", "d2d4", "e5d4", "f3g5", "g8f6", "g5f7", "e8f7", "f1c4"),
        listOf("e2e4", "e7e5", "g1f3", "d7d6", "d2d4", "g8f6", "f3g5", "h7h6", "g5f7", "e8f7", "f1c4"),

        // Sicilian Defense (1...c5) -> Sicilian Alien Nxf7!!
        listOf("e2e4", "c7c5", "g1f3", "b8c6", "d2d4", "c5d4", "f3g5", "h7h6", "g5f7", "e8f7", "f1c4", "e7e6", "e1g1"),
        listOf("e2e4", "c7c5", "g1f3", "b8c6", "d2d4", "c5d4", "f3g5", "g8f6", "g5f7", "e8f7", "f1c4", "e7e6", "e1g1"),
        listOf("e2e4", "c7c5", "g1f3", "b8c6", "d2d4", "c5d4", "f3g5", "e7e6", "g5f7", "e8f7", "f1d3"),
        listOf("e2e4", "c7c5", "g1f3", "d7d6", "d2d4", "c5d4", "f3g5", "g8f6", "g5f7", "e8f7", "f1c4", "e7e6", "e1g1"),
        listOf("e2e4", "c7c5", "g1f3", "d7d6", "d2d4", "c5d4", "f3g5", "h7h6", "g5f7", "e8f7", "f1c4"),
        listOf("e2e4", "c7c5", "g1f3", "e7e6", "d2d4", "c5d4", "f3g5", "h7h6", "g5f7", "e8f7", "f1d3"),
        listOf("e2e4", "c7c5", "g1f3", "e7e6", "d2d4", "c5d4", "f3g5", "g8f6", "g5f7", "e8f7", "f1d3"),

        // Scandinavian (1...d5), Pirc (1...d6), Modern (1...g6), Alekhine (1...Nf6), Nimzowitsch (1...Nc6)
        listOf("e2e4", "d7d5", "e4d5", "d8d5", "b1c3", "d5a5", "d2d4", "g8f6", "g1f3", "c7c6", "f3g5", "h7h6", "g5f7", "e8f7", "f1c4"),
        listOf("e2e4", "d7d5", "e4d5", "d8d5", "b1c3", "d5d8", "d2d4", "g8f6", "g1f3", "c7c6", "f3g5", "h7h6", "g5f7", "e8f7", "f1c4"),
        listOf("e2e4", "d7d5", "e4d5", "g8f6", "b1c3", "f6d5", "g1f3", "c8f5", "f3g5", "h7h6", "g5f7", "e8f7", "f1c4"),
        listOf("e2e4", "d7d6", "d2d4", "g8f6", "b1c3", "g7g6", "g1f3", "f8g7", "f3g5", "h7h6", "g5f7", "e8f7", "f1c4"),
        listOf("e2e4", "g7g6", "d2d4", "f8g7", "g1f3", "d7d6", "f3g5", "h7h6", "g5f7", "e8f7", "f1c4"),
        listOf("e2e4", "g8f6", "b1c3", "d7d5", "e4d5", "f6d5", "g1f3", "c8f5", "f3g5", "h7h6", "g5f7", "e8f7", "f1c4"),
        listOf("e2e4", "b8c6", "d2d4", "d7d5", "b1c3", "d5e4", "c3e4", "g8f6", "e4g5", "h7h6", "g5f7", "e8f7", "g1f3")
    )

    private fun remapNc3ToNd2(line: List<String>): List<String> = line.map {
        when (it) {
            "b1c3" -> "b1d2"
            "c3e4" -> "d2e4"
            else -> it
        }
    }

    private val alienCaroSharedDevNd2: List<List<String>> = alienCaroSharedDevNc3.map(::remapNc3ToNd2)

    private val alienGambitLines: List<List<String>> =
        alienMainCaroPostNf3Lines.map { alienCaroNc3Prefix + it } +
            alienCaroSharedDevNc3 +
            alienCaro3rdMoveNc3Only +
            alienMainCaroPostNf3Lines.map { alienCaroNd2Prefix + it } +
            alienCaroSharedDevNd2 +
            alienCaro3rdMoveNd2Only +
            alienOtherOpeningsLines

    private val alienGambitNd2Lines: List<List<String>> =
        alienMainCaroPostNf3Lines.map { alienCaroNd2Prefix + it } +
            alienCaroSharedDevNd2 +
            alienCaro3rdMoveNd2Only +
            alienMainCaroPostNf3Lines.map { alienCaroNc3Prefix + it } +
            alienCaroSharedDevNc3 +
            alienCaro3rdMoveNc3Only +
            alienOtherOpeningsLines

    private val whiteLines: Map<String, List<List<String>>> = mapOf(
        "italian" to listOf(
            listOf("e2e4", "e7e5", "g1f3", "b8c6", "f1c4", "f8c5", "c2c3", "g8f6", "d2d4"),
            listOf("e2e4", "e7e5", "g1f3", "b8c6", "f1c4", "f8c5", "d2d3", "g8f6", "e1g1"),
            listOf("e2e4", "e7e5", "g1f3", "b8c6", "f1c4", "g8f6", "d2d3", "f8c5", "c2c3"),
            listOf("e2e4", "e7e5", "g1f3", "b8c6", "f1c4", "g8f6", "f3g5", "d7d5", "e4d5"),
            listOf("e2e4", "e7e5", "g1f3", "d7d6", "f1c4", "f8e7", "d2d4"),
            listOf("e2e4", "e7e5", "g1f3", "b8c6", "f1c4", "f8e7", "d2d4")
        ),
        "ruy_lopez" to listOf(
            listOf("e2e4", "e7e5", "g1f3", "b8c6", "f1b5", "a7a6", "b5a4", "g8f6", "e1g1", "f8e7", "f1e1"),
            listOf("e2e4", "e7e5", "g1f3", "b8c6", "f1b5", "a7a6", "b5a4", "d7d6", "c2c3"),
            listOf("e2e4", "e7e5", "g1f3", "b8c6", "f1b5", "g8f6", "e1g1", "f6e4", "d2d4"),
            listOf("e2e4", "e7e5", "g1f3", "b8c6", "f1b5", "d7d6", "d2d4"),
            listOf("e2e4", "e7e5", "g1f3", "b8c6", "f1b5", "f8c5", "c2c3")
        ),
        "queens_gambit" to listOf(
            listOf("d2d4", "d7d5", "c2c4", "e7e6", "b1c3", "g8f6", "c1g5", "f8e7", "e2e3"),
            listOf("d2d4", "d7d5", "c2c4", "e7e6", "b1c3", "g8f6", "c4d5", "e6d5", "c1g5"),
            listOf("d2d4", "d7d5", "c2c4", "c7c6", "g1f3", "g8f6", "b1c3"),
            listOf("d2d4", "d7d5", "c2c4", "c7c6", "b1c3", "g8f6", "g1f3"),
            listOf("d2d4", "d7d5", "c2c4", "d5c4", "g1f3", "g8f6", "e2e3"),
            listOf("d2d4", "d7d5", "c2c4", "d5c4", "e2e3", "g8f6", "f1c4"),
            listOf("d2d4", "g8f6", "c2c4", "e7e6", "b1c3"),
            listOf("d2d4", "g8f6", "c2c4", "g7g6", "b1c3")
        ),
        "london" to listOf(
            listOf("d2d4", "d7d5", "c1f4", "g8f6", "e2e3", "e7e6", "g1f3", "f8d6", "f4g3"),
            listOf("d2d4", "d7d5", "c1f4", "c7c5", "e2e3", "b8c6", "c2c3"),
            listOf("d2d4", "d7d5", "c1f4", "c7c5", "c2c3", "b8c6", "e2e3"),
            listOf("d2d4", "g8f6", "c1f4", "g7g6", "e2e3", "f8g7", "g1f3"),
            listOf("d2d4", "g8f6", "c1f4", "e7e6", "e2e3", "d7d5", "g1f3"),
            listOf("d2d4", "g8f6", "c1f4", "d7d5", "e2e3")
        ),
        "english" to listOf(
            listOf("c2c4", "e7e5", "b1c3", "g8f6", "g2g3", "f8b4", "f1g2"),
            listOf("c2c4", "e7e5", "b1c3", "b8c6", "g2g3", "g7g6", "f1g2"),
            listOf("c2c4", "c7c5", "b1c3", "b8c6", "g2g3", "g7g6", "f1g2"),
            listOf("c2c4", "g8f6", "b1c3", "e7e6", "g1f3"),
            listOf("c2c4", "e7e6", "b1c3", "d7d5", "d2d4")
        ),
        "vienna" to listOf(
            listOf("e2e4", "e7e5", "b1c3", "g8f6", "f1c4", "f6e4", "d1h5"),
            listOf("e2e4", "e7e5", "b1c3", "g8f6", "f2f4", "d7d5", "f4e5"),
            listOf("e2e4", "e7e5", "b1c3", "b8c6", "f1c4", "f8c5", "d1g4"),
            listOf("e2e4", "e7e5", "b1c3", "f8c5", "f1c4", "g8f6", "d2d3")
        ),
        "scotch" to listOf(
            listOf("e2e4", "e7e5", "g1f3", "b8c6", "d2d4", "e5d4", "f3d4", "f8c5", "c1e3"),
            listOf("e2e4", "e7e5", "g1f3", "b8c6", "d2d4", "e5d4", "f3d4", "f8c5", "d4c6"),
            listOf("e2e4", "e7e5", "g1f3", "b8c6", "d2d4", "e5d4", "f3d4", "g8f6", "d4c6")
        ),
        "kings_gambit" to listOf(
            listOf("e2e4", "e7e5", "f2f4", "e5f4", "g1f3", "g7g5"),
            listOf("e2e4", "e7e5", "f2f4", "e5f4", "f1c4", "g8f6")
        ),
        "evans_gambit" to listOf(
            listOf("e2e4", "e7e5", "g1f3", "b8c6", "f1c4", "f8c5", "b2b4", "c5b4"),
            listOf("e2e4", "e7e5", "g1f3", "b8c6", "f1c4", "f8c5", "b2b4", "c5b6", "d2d4")
        ),
        "four_knights" to listOf(
            listOf("e2e4", "e7e5", "g1f3", "b8c6", "b1c3", "g8f6", "f1b5", "f8b4"),
            listOf("e2e4", "e7e5", "g1f3", "b8c6", "b1c3", "g8f6", "d2d4", "e5d4")
        ),
        "ponziani" to listOf(
            listOf("e2e4", "e7e5", "g1f3", "b8c6", "c2c3", "g8f6"),
            listOf("e2e4", "e7e5", "g1f3", "b8c6", "c2c3", "f8c5")
        ),
        "alapin" to listOf(
            listOf("e2e4", "c7c5", "c2c3", "g8f6", "e4e5", "f6d5"),
            listOf("e2e4", "c7c5", "c2c3", "d7d5", "e4d5", "d8d5")
        ),
        "smith_morra" to listOf(
            listOf("e2e4", "c7c5", "d2d4", "c5d4", "c2c3", "d4c3", "b1c3", "b8c6"),
            listOf("e2e4", "c7c5", "d2d4", "c5d4", "c2c3", "d4c3", "b1c3", "d7d6")
        ),
        "grand_prix" to listOf(
            listOf("e2e4", "c7c5", "b1c3", "d7d6", "f2f4", "g8f6"),
            listOf("e2e4", "c7c5", "b1c3", "b8c6", "f2f4", "g7g6")
        ),
        "catalan" to listOf(
            listOf("d2d4", "g8f6", "c2c4", "e7e6", "g2g3", "d7d5", "f1g2", "f8e7"),
            listOf("d2d4", "g8f6", "c2c4", "e7e6", "g2g3", "d7d5", "f1g2", "d5c4")
        ),
        "jobava_london" to listOf(
            listOf("d2d4", "g8f6", "b1c3", "d7d5", "c1f4", "c7c6"),
            listOf("d2d4", "g8f6", "b1c3", "e7e6", "c1f4", "d7d5")
        ),
        "trompowsky" to listOf(
            listOf("d2d4", "g8f6", "c1g5", "d7d5", "e2e3", "c7c5"),
            listOf("d2d4", "g8f6", "c1g5", "f6e4", "g5h4", "d7d5")
        ),
        "reti" to listOf(
            listOf("g1f3", "d7d5", "c2c4", "d5d4", "b2b4", "g8f6"),
            listOf("g1f3", "d7d5", "c2c4", "e7e6", "g2g3", "g8f6")
        ),
        "kia" to listOf(
            listOf("g1f3", "d7d5", "g2g3", "g8f6", "f1g2", "e7e6"),
            listOf("g1f3", "g8f6", "g2g3", "g7g6", "f1g2", "f8g7")
        ),
        "nimzo_larsen" to listOf(
            listOf("b2b3", "d7d5", "c1b2", "g8f6", "g1f3", "e7e6"),
            listOf("b2b3", "e7e5", "c1b2", "b8c6", "g1f3", "f8d6")
        ),
        "colle_system" to listOf(
            listOf("d2d4", "d7d5", "g1f3", "g8f6", "e2e3", "e7e6", "f1d3", "c7c5", "c2c3", "b8c6", "b1d2"),
            listOf("d2d4", "g8f6", "g1f3", "d7d5", "e2e3", "c7c5", "c2c3", "b8c6", "f1d3"),
            listOf("d2d4", "d7d5", "g1f3", "c7c5", "e2e3", "b8c6", "c2c3", "g8f6", "f1d3")
        ),
        "alien_gambit" to alienGambitLines,
        "alien_gambit_nd2" to alienGambitNd2Lines,
        "bongcloud" to bongcloudReplies.map { listOf("e2e4", it, "e1e2") } + listOf(
            listOf("e2e4", "e7e5", "e1e2", "b8c6", "e2e3", "g8f6", "d2d3"),
            listOf("e2e4", "e7e5", "e1e2", "g8f6", "e2e3", "b8c6", "d2d3"),
            listOf("e2e4", "e7e5", "e1e2", "d7d5", "e4d5", "d8d5", "e2e1")
        ),
        "dog_gambit" to dogReplies.map { listOf("c2c3", it, "b1a3") } + listOf(
            listOf("c2c3", "e7e5", "b1a3", "d7d5", "a3c2", "g8f6", "d2d4"),
            listOf("c2c3", "e7e5", "b1a3", "g8f6", "a3c2", "b8c6", "d2d4"),
            listOf("c2c3", "e7e5", "b1a3", "b8c6", "a3c2", "g8f6", "d2d4"),
            listOf("c2c3", "d7d5", "b1a3", "e7e5", "a3c2", "g8f6", "d2d4"),
            listOf("c2c3", "d7d5", "b1a3", "g8f6", "a3c2", "c7c5", "d2d4"),
            listOf("c2c3", "c7c5", "b1a3", "b8c6", "a3c2", "g8f6", "d2d4"),
            listOf("c2c3", "g8f6", "b1a3", "d7d5", "a3c2", "c7c5", "d2d4"),
            listOf("c2c3", "g8f6", "b1a3", "e7e5", "a3c2", "b8c6", "d2d4")
        )
    )

    private val blackLines: Map<String, List<List<String>>> = mapOf(
        "sicilian" to listOf(
            listOf("e2e4", "c7c5", "g1f3", "d7d6", "d2d4", "c5d4", "f3d4", "g8f6", "b1c3", "a7a6"),
            listOf("e2e4", "c7c5", "g1f3", "b8c6", "d2d4", "c5d4", "f3d4", "g8f6"),
            listOf("e2e4", "c7c5", "b1c3", "b8c6", "g2g3", "g7g6")
        ),
        "french" to listOf(
            listOf("e2e4", "e7e6", "d2d4", "d7d5", "b1c3", "g8f6"),
            listOf("e2e4", "e7e6", "d2d4", "d7d5", "e4e5", "c7c5"),
            listOf("e2e4", "e7e6", "d2d4", "d7d5", "e4d5", "e6d5")
        ),
        "caro_kann" to listOf(
            listOf("e2e4", "c7c6", "d2d4", "d7d5", "b1c3", "d5e4", "c3e4", "c8f5"),
            listOf("e2e4", "c7c6", "d2d4", "d7d5", "e4e5", "c8f5"),
            listOf("e2e4", "c7c6", "d2d4", "d7d5", "e4d5", "c6d5")
        ),
        "kings_indian" to listOf(
            listOf("d2d4", "g8f6", "c2c4", "g7g6", "b1c3", "f8g7", "e2e4", "d7d6", "g1f3", "e8g8"),
            listOf("c2c4", "g8f6", "b1c3", "g7g6", "d2d4", "f8g7")
        ),
        "queens_gambit_declined" to listOf(
            listOf("d2d4", "d7d5", "c2c4", "e7e6", "b1c3", "g8f6", "c1g5", "f8e7", "e2e3", "e8g8"),
            listOf("d2d4", "d7d5", "g1f3", "g8f6", "c2c4", "e7e6")
        ),
        "scandinavian" to listOf(
            listOf("e2e4", "d7d5", "e4d5", "d8d5", "b1c3", "d5a5"),
            listOf("e2e4", "d7d5", "e4d5", "g8f6")
        ),
        "pirc" to listOf(
            listOf("e2e4", "d7d6", "d2d4", "g8f6", "b1c3", "g7g6", "g1f3", "f8g7")
        ),
        "sicilian_najdorf" to listOf(
            listOf("e2e4", "c7c5", "g1f3", "d7d6", "d2d4", "c5d4", "f3d4", "g8f6", "b1c3", "a7a6"),
            listOf("e2e4", "c7c5", "g1f3", "d7d6", "d2d4", "c5d4", "f3d4", "g8f6", "b1c3", "e7e5")
        ),
        "sicilian_dragon" to listOf(
            listOf("e2e4", "c7c5", "g1f3", "d7d6", "d2d4", "c5d4", "f3d4", "g8f6", "b1c3", "g7g6", "c1e3", "f8g7"),
            listOf("e2e4", "c7c5", "g1f3", "d7d6", "d2d4", "c5d4", "f3d4", "g8f6", "b1c3", "g7g6", "f1e2", "f8g7")
        ),
        "accelerated_dragon" to listOf(
            listOf("e2e4", "c7c5", "g1f3", "b8c6", "d2d4", "c5d4", "f3d4", "g7g6", "b1c3", "f8g7"),
            listOf("e2e4", "c7c5", "g1f3", "b8c6", "d2d4", "c5d4", "f3d4", "g7g6", "c2c4", "f8g7")
        ),
        "petrov" to listOf(
            listOf("e2e4", "e7e5", "g1f3", "g8f6", "f3e5", "d7d6"),
            listOf("e2e4", "e7e5", "g1f3", "g8f6", "f3e5", "d8e7")
        ),
        "philidor" to listOf(
            listOf("e2e4", "e7e5", "g1f3", "d7d6", "d2d4", "e5d4"),
            listOf("e2e4", "e7e5", "g1f3", "d7d6", "f1c4", "c7c6")
        ),
        "stafford" to listOf(
            listOf("e2e4", "e7e5", "g1f3", "g8f6", "f3e5", "b8c6", "e5c6", "d7c6"),
            listOf("e2e4", "e7e5", "g1f3", "g8f6", "f3e5", "b8c6", "d2d4", "d7d6")
        ),
        "alekhine" to listOf(
            listOf("e2e4", "g8f6", "e4e5", "f6d5", "d2d4", "d7d6"),
            listOf("e2e4", "g8f6", "e4e5", "f6d5", "g1f3", "d7d6")
        ),
        "modern" to listOf(
            listOf("e2e4", "g7g6", "d2d4", "f8g7", "b1c3", "d7d6"),
            listOf("e2e4", "g7g6", "d2d4", "f8g7", "g1f3", "d7d6")
        ),
        "slav" to listOf(
            listOf("d2d4", "d7d5", "c2c4", "c7c6", "g1f3", "g8f6"),
            listOf("d2d4", "d7d5", "c2c4", "c7c6", "b1c3", "g8f6")
        ),
        "queens_gambit_accepted" to listOf(
            listOf("d2d4", "d7d5", "c2c4", "d5c4", "e2e3", "g8f6"),
            listOf("d2d4", "d7d5", "c2c4", "d5c4", "g1f3", "g8f6")
        ),
        "nimzo_indian" to listOf(
            listOf("d2d4", "g8f6", "c2c4", "e7e6", "b1c3", "f8b4", "e2e3", "e8g8"),
            listOf("d2d4", "g8f6", "c2c4", "e7e6", "b1c3", "f8b4", "a2a3", "b4c3")
        ),
        "grunfeld" to listOf(
            listOf("d2d4", "g8f6", "c2c4", "g7g6", "b1c3", "d7d5", "c4d5", "f6d5"),
            listOf("d2d4", "g8f6", "c2c4", "g7g6", "b1c3", "d7d5", "e2e4", "d5e4")
        ),
        "dutch" to listOf(
            listOf("d2d4", "f7f5", "c2c4", "g8f6", "b1c3", "e7e6"),
            listOf("d2d4", "f7f5", "g1f3", "g8f6", "g2g3", "e7e6")
        ),
        "budapest" to listOf(
            listOf("d2d4", "g8f6", "c2c4", "e7e5", "d4e5", "f6g4"),
            listOf("d2d4", "g8f6", "c2c4", "e7e5", "d4e5", "f6e4")
        )
    )

    private fun buildBook(lines: Map<String, List<List<String>>>): Map<String, Map<String, String>> {
        val book = HashMap<String, MutableMap<String, String>>()
        for ((openingKey, moveLines) in lines) {
            val positions = HashMap<String, String>()
            for (line in moveLines) {
                var pos = ChessPosition.start()
                for (uci in line) {
                    val key = pos.posKey()
                    val move = pos.parseUciMove(uci) ?: break
                    // First prioritized line locks the single authoritative guiding arrow for this position
                    if (!positions.containsKey(key)) {
                        positions[key] = uci
                    }
                    pos = pos.applyMove(move)
                }
            }
            book[openingKey] = positions
        }
        return book
    }

    private val whiteBook: Map<String, Map<String, String>> by lazy { buildBook(whiteLines) }
    private val blackBook: Map<String, Map<String, String>> by lazy { buildBook(blackLines) }

    fun allWhiteLines(): Map<String, List<List<String>>> = whiteLines
    fun allBlackLines(): Map<String, List<List<String>>> = blackLines

    fun isAlienKey(openingKey: String): Boolean =
        openingKey == "alien_gambit" || openingKey == "alien_gambit_nd2"

    fun hasExactBookMove(pos: ChessPosition, openingKey: String): Boolean {
        if (openingKey.isEmpty() || pos.fullmoveNumber > 16) return false
        val book = if (pos.whiteToMove) whiteBook else blackBook
        val uci = book[openingKey]?.get(pos.posKey()) ?: return false
        return pos.parseUciMove(uci) != null
    }

    fun hasDirectAlienGuide(pos: ChessPosition, openingKey: String): Boolean {
        if (!pos.whiteToMove || !isAlienKey(openingKey)) return false
        return hasExactBookMove(pos, openingKey) || findDynamicAlienGambitMove(pos, openingKey) != null
    }

    fun preferredOpeningMoves(pos: ChessPosition, openingKey: String): List<String> {
        if (openingKey.isEmpty() || pos.fullmoveNumber > 16) return emptyList()
        val key = pos.posKey()
        val book = if (pos.whiteToMove) whiteBook else blackBook
        val uci = book[openingKey]?.get(key)
        if (uci != null && pos.parseUciMove(uci) != null) {
            return listOf(uci)
        }
        if (isAlienKey(openingKey) && pos.whiteToMove) {
            val dyn = findDynamicAlienGambitMove(pos, openingKey)
            if (dyn != null) return listOf(dyn.uci)
        }
        return emptyList()
    }

    data class OpeningSearchParams(val movetimeMs: Int, val multipv: Int)

    fun recommendedSearchParams(
        pos: ChessPosition,
        openingKey: String,
        userMovetimeMs: Int,
        userMoveCount: Int,
        isPlayerTurn: Boolean
    ): OpeningSearchParams {
        if (!isPlayerTurn) {
            return OpeningSearchParams(minOf(userMovetimeMs, 140), 1)
        }
        if (isAlienKey(openingKey)) {
            if (hasDirectAlienGuide(pos, openingKey)) {
                return OpeningSearchParams(userMovetimeMs, 1)
            }
            val boostedTime = if (userMovetimeMs in 300..649 && pos.fullmoveNumber in 6..24) {
                650
            } else {
                userMovetimeMs
            }
            return OpeningSearchParams(boostedTime, maxOf(userMoveCount, 4))
        }
        return OpeningSearchParams(userMovetimeMs, userMoveCount)
    }

    fun applyOpeningPreference(
        pos: ChessPosition,
        suggestions: List<MoveSuggestion>,
        openingKey: String
    ): List<MoveSuggestion> {
        if (openingKey.isEmpty()) return suggestions

        val isAlien = isAlienKey(openingKey) && pos.whiteToMove
        val byMove = suggestions.associateBy { it.move }
        val top = suggestions.firstOrNull()
        val topScore = MoveQualityClassifier.scoreForSideToMove(pos, top?.evaluation)
        val fallbackEval = top?.evaluation

        // 0. Never suppress an immediate forced Checkmate-in-N found by Stockfish!
        val topIsForcedMate = top != null && topScore != null && topScore >= 90_000

        // 1. Exact single-arrow book guidance (up to Move 16)
        if (pos.fullmoveNumber <= 16) {
            val book = if (pos.whiteToMove) whiteBook else blackBook
            val uci = book[openingKey]?.get(pos.posKey())
            if (uci != null) {
                val move = pos.parseUciMove(uci)
                if (move != null) {
                    val existing = byMove[uci]
                    val existingScore = MoveQualityClassifier.scoreForSideToMove(pos, existing?.evaluation)
                    val bookIsMate = pos.applyMove(move).isCheckmate() ||
                        (existingScore != null && topScore != null && existingScore >= topScore)

                    if (topIsForcedMate && top!!.move != uci && !bookIsMate &&
                        (existingScore == null || topScore!! > existingScore)
                    ) {
                        val mateMove = top.copy(reason = if (isAlien) "Alien Gambit · Chiếu hết bắt buộc!!" else top.reason)
                        return if (isAlien) listOf(mateMove) else listOf(mateMove) + suggestions.filter { it.move != top.move }
                    }

                    // Post-sacrifice (move 8+): if Black blundered massively (+350cp+) and book move misses a huge refutation, let Stockfish crush!
                    val isCrushingBetter = isAlien &&
                        pos.fullmoveNumber >= 8 &&
                        uci !in ALIEN_BRILLIANT_SAC_MOVES &&
                        !pos.givesCheck(move) &&
                        top != null && top.move != uci &&
                        topScore != null && topScore >= 350 &&
                        (
                            (existingScore != null && topScore - existingScore >= 220) ||
                                (existingScore == null && topScore >= 600 && !pos.isCapture(move))
                            )
                    if (isCrushingBetter) {
                        val crush = top!!.copy(reason = "Alien Gambit · Chớp thời cơ thắng lớn!")
                        return if (pos.fullmoveNumber <= 12) listOf(crush) else listOf(crush) + suggestions.filter { it.move != top.move }
                    }

                    val san = existing?.san ?: pos.toSan(move)
                    val (cat, reason) = classifyBookGuidance(pos, move, uci, openingKey)
                    return listOf(
                        MoveSuggestion(
                            move = uci,
                            san = san,
                            category = cat,
                            evaluation = existing?.evaluation ?: fallbackEval,
                            depth = existing?.depth ?: 0,
                            lossCp = existing?.lossCp ?: 0,
                            reason = reason
                        )
                    )
                }
            }
        }

        // 2. Dynamic Alien Gambit Trap & Knight-Sacrifice Engine when off-book
        if (isAlien) {
            val dyn = findDynamicAlienGambitMove(pos, openingKey)
            if (dyn != null) {
                val move = pos.parseUciMove(dyn.uci)
                if (move != null) {
                    val existing = byMove[dyn.uci]
                    val existingScore = MoveQualityClassifier.scoreForSideToMove(pos, existing?.evaluation)
                    val dynIsMate = pos.applyMove(move).isCheckmate()
                    if (topIsForcedMate && top!!.move != dyn.uci && !dynIsMate &&
                        (existingScore == null || topScore!! > existingScore)
                    ) {
                        return listOf(top.copy(reason = "Alien Gambit · Chiếu hết bắt buộc!!"))
                    }
                    val san = existing?.san ?: pos.toSan(move)
                    return listOf(
                        MoveSuggestion(
                            move = dyn.uci,
                            san = san,
                            category = dyn.category,
                            evaluation = existing?.evaluation ?: fallbackEval,
                            depth = existing?.depth ?: 0,
                            lossCp = existing?.lossCp ?: 0,
                            reason = dyn.reason
                        )
                    )
                }
            }

            // 3. Post-book Tal / Witty_Alien attacking selector (unleashes sharpest king hunt within <= 85cp of Stockfish #1!)
            val occupiedCount = java.lang.Long.bitCount(pos.occupiedBitboard)
            if (suggestions.isNotEmpty()) {
                val chosen = chooseTalAttackSuggestion(pos, suggestions)
                if (pos.fullmoveNumber <= 12 && occupiedCount >= 22) {
                    return listOf(chosen.first())
                }
                if (pos.fullmoveNumber <= 24 && occupiedCount >= 16) {
                    return chosen
                }
            }
        }

        return suggestions
    }

    private data class AlienGuidedMove(
        val uci: String,
        val category: MoveCategory,
        val reason: String
    )

    private val ALIEN_BRILLIANT_SAC_MOVES = setOf(
        "g5f7", "e5f7", "g5e6", "e1e6", "c1h6", "c4f7", "c4e6", "f3e5", "e5g6", "e5c6"
    )

    private fun classifyBookGuidance(
        pos: ChessPosition,
        move: ChessPosition.Move,
        uci: String,
        openingKey: String
    ): Pair<MoveCategory, String> {
        if (isAlienKey(openingKey)) {
            val piece = pos.pieceAt(move.from)
            val isSac = uci in setOf("g5f7", "e5f7", "g5e6", "e1e6", "c1h6", "c4f7") ||
                (piece == 'N' && (move.to == 53 || move.to == 44)) ||
                (uci == "c4e6" && pos.pieceAt(44) == 'p')
            if (isSac) return MoveCategory.BRILLIANT to "Alien Gambit · Bắt buộc thí Mã!!"
            if (uci == "f1c4" && pos.pieceAt(35) == 'q') return MoveCategory.BEST to "Alien Gambit · Bẫy Bc4 bắt Hậu!!"
            if (uci == "f3e5" && pos.givesCheck(move)) return MoveCategory.BEST to "Alien Gambit · Đòn chiếu bẫy Ne5+!"
            if (uci == "e5g6" && pos.givesCheck(move)) return MoveCategory.BEST to "Alien Gambit · Chĩa Vua-Xe Ng6+!"
            return MoveCategory.BEST to "Chỉ dẫn Alien Gambit"
        }
        return MoveCategory.BEST to "Trong sách khai cuộc"
    }

    /**
     * Off-book dynamic Alien Gambit guide (both 3.Nc3 & 3.Nd2):
     * 1) Pre-sacrifice: steers setup and forces mandatory Knight sacrifice on f7 (or Ne6!! / h4 vs Bg6).
     * 2) Post-sacrifice (moves 6..14): hunts Mate-in-1, Ng6+ forks, Ne5+ pin-breakers, Bc4!! Queen traps,
     *    captures hanging g4/h8 pieces, conducts Ke6 king hunts (Qe2 / g4 / Nxc6+), and develops g1f3.
     */
    private fun findDynamicAlienGambitMove(pos: ChessPosition, openingKey: String = "alien_gambit"): AlienGuidedMove? {
        if (!pos.whiteToMove || pos.fullmoveNumber > 14) return null
        val occupiedCount = java.lang.Long.bitCount(pos.occupiedBitboard)
        if (occupiedCount < 22) return null

        val legal = pos.legalMoves()
        if (legal.isEmpty()) return null
        val legalByUci = legal.associateBy { it.uci() }

        // 0. Immediate Mate-in-1 is always top priority
        val mateInOne = legal.firstOrNull { pos.applyMove(it).isCheckmate() }
        if (mateInOne != null) {
            return AlienGuidedMove(mateInOne.uci(), MoveCategory.BRILLIANT, "Alien Gambit · Chiếu hết!!")
        }

        val whiteKnights = java.lang.Long.bitCount(pos.whiteBitboard and pos.knightsBitboard)
        val blackKingSq = pos.kingSquare(false)
        val sacrificePending = whiteKnights >= 2 &&
            occupiedCount >= 27 &&
            pos.fullmoveNumber <= 12 &&
            (blackKingSq == 60 || pos.pieceAt(53) == 'p')

        if (!sacrificePending) {
            // Post-sacrifice trap hunter (Black King moved out of e8 or f7 pawn is gone)
            val alienActive = blackKingSq != 60 || pos.pieceAt(53) != 'p' || whiteKnights <= 1
            if (alienActive) {
                findPostSacrificeTrap(pos, legal, legalByUci, blackKingSq, whiteKnights)?.let { return it }
            }
            if (whiteKnights == 1 && pos.fullmoveNumber <= 10 && pos.pieceAt(6) == 'N' && !pos.isInCheck(true)) {
                val nf3 = legalByUci["g1f3"]
                if (nf3 != null && isSafeSetupMove(pos, nf3)) {
                    return AlienGuidedMove("g1f3", MoveCategory.BEST, "Chỉ dẫn Alien Gambit")
                }
            }
            return null
        }

        // 0b. Before setup/sacrifice: if Black blundered a whole Queen or Rook for free, snap it off!
        var bestPreSacCap: ChessPosition.Move? = null
        var bestPreSacNet = 449
        for (mv in legal) {
            val target = pos.pieceAt(mv.to)
            if (target == '.' || target.lowercaseChar() == 'p') continue
            val net = immediateCaptureNetCp(pos, mv)
            if (net > bestPreSacNet) {
                bestPreSacNet = net
                bestPreSacCap = mv
            }
        }
        if (bestPreSacCap != null) {
            return AlienGuidedMove(bestPreSacCap.uci(), MoveCategory.BEST, "Alien Gambit · Bắt quân treo!")
        }

        // 1. MANDATORY KNIGHT SACRIFICE ON f7 (sq 53) — avoid blundering 6.Nxf7?? Bxf7 if Bg6 guards f7!
        val bishopGuardsF7 = pos.pieceAt(46) == 'b' && pos.pieceAt(53) == 'p' && blackKingSq == 60
        if (!bishopGuardsF7) {
            val nxf7 = legal.firstOrNull { pos.pieceAt(it.from) == 'N' && it.to == 53 }
            if (nxf7 != null) {
                return AlienGuidedMove(nxf7.uci(), MoveCategory.BRILLIANT, "Alien Gambit · Bắt buộc thí Mã f7!!")
            }
        } else {
            // 4...Bf5 5.Ng5 Bg6 -> strike with h4!
            legalByUci["h2h4"]?.let {
                if (isSafeSetupMove(pos, it)) {
                    return AlienGuidedMove("h2h4", MoveCategory.BEST, "Chỉ dẫn Alien Gambit · Đẩy h4! đánh Bg6")
                }
            }
        }

        // 2. Alternative Knight sacrifice on e6 (sq 44) / h7 (sq 55) if Knight is already on g5 (sq 38)
        if (pos.pieceAt(38) == 'N') {
            val ne6 = legalByUci["g5e6"]
            if (ne6 != null) {
                return AlienGuidedMove("g5e6", MoveCategory.BRILLIANT, "Alien Gambit · Bắt buộc thí Mã e6!!")
            }
            val nxh7 = legalByUci["g5h7"]
            if (nxh7 != null && pos.pieceAt(55) != '.') {
                return AlienGuidedMove("g5h7", MoveCategory.BRILLIANT, "Alien Gambit · Bắt buộc thí Mã h7!!")
            }
        }

        // 3. If in check while a Knight is poised on g5 (38) or e5 (36), answer check without retreating that Knight
        if (pos.isInCheck(true) && (pos.pieceAt(38) == 'N' || pos.pieceAt(36) == 'N')) {
            for (pref in listOf("c1d2", "c2c3", "b1c3", "b1d2", "f1e2", "d1d2")) {
                val mv = legalByUci[pref]
                if (mv != null) {
                    return AlienGuidedMove(pref, MoveCategory.BEST, "Chỉ dẫn Alien Gambit")
                }
            }
            val keepPoised = legal.firstOrNull { it.from != 38 && it.from != 36 }
            if (keepPoised != null) {
                return AlienGuidedMove(keepPoised.uci(), MoveCategory.BEST, "Chỉ dẫn Alien Gambit")
            }
        }

        // 4. Jump a Knight to Launchpad g5 (sq 38) or e5 (sq 36) -> 1 move away from Nxf7!!
        val launchCandidates = listOf("e4g5", "f3g5", "h3g5", "f3e5", "c4e5", "d3e5", "g4e5")
        for (uci in launchCandidates) {
            val mv = legalByUci[uci] ?: continue
            if (pos.pieceAt(mv.from) == 'N' && isSafeAlienLaunchpad(pos, mv)) {
                return AlienGuidedMove(uci, MoveCategory.BEST, "Chỉ dẫn Alien Gambit · Đưa Mã dọa thí f7")
            }
        }
        val anySafeLaunch = legal.firstOrNull {
            pos.pieceAt(it.from) == 'N' && (it.to == 38 || it.to == 36) && isSafeAlienLaunchpad(pos, it)
        }
        if (anySafeLaunch != null) {
            return AlienGuidedMove(anySafeLaunch.uci(), MoveCategory.BEST, "Chỉ dẫn Alien Gambit · Đưa Mã dọa thí f7")
        }

        // 5. Fastest setup moves toward Ng5 / Ne5 -> Nxf7!!
        legalByUci["e2e4"]?.let {
            if (isSafeSetupMove(pos, it)) return AlienGuidedMove("e2e4", MoveCategory.BEST, "Chỉ dẫn Alien Gambit")
        }
        for (uci in listOf("c3e4", "d2e4", "f3e4")) {
            val mv = legalByUci[uci] ?: continue
            if (pos.pieceAt(mv.from) == 'N' && isSafeSetupMove(pos, mv)) {
                return AlienGuidedMove(uci, MoveCategory.BEST, "Chỉ dẫn Alien Gambit")
            }
        }
        if (pos.pieceAt(11) == 'P' && pos.pieceAt(35) == 'p') {
            legalByUci["e4d5"]?.let {
                return AlienGuidedMove("e4d5", MoveCategory.BEST, "Chỉ dẫn Alien Gambit")
            }
        }
        val setupOrder = if (openingKey == "alien_gambit_nd2") {
            listOf("d2d4", "b1d2", "g1f3", "b1c3", "f1c4", "d2d3", "f1d3")
        } else {
            listOf("d2d4", "g1f3", "b1c3", "f1c4", "d2d3", "b1d2", "f1d3")
        }
        for (uci in setupOrder) {
            val mv = legalByUci[uci] ?: continue
            if (isSafeSetupMove(pos, mv)) {
                return AlienGuidedMove(uci, MoveCategory.BEST, "Chỉ dẫn Alien Gambit")
            }
        }

        // 6. Forced Knight Sacrifice Check/Launchpad ONLY when not donating directly into an enemy pawn
        val forcedCheckSac = legal.firstOrNull {
            pos.pieceAt(it.from) == 'N' &&
                (it.to == 43 || it.to == 45) &&
                pos.applyMove(it).let { after -> after.isInCheck(false) && !isAttackedByBlackPawn(after, it.to) }
        }
        if (forcedCheckSac != null) {
            return AlienGuidedMove(forcedCheckSac.uci(), MoveCategory.BRILLIANT, "Alien Gambit · Bắt buộc lao Mã thí!!")
        }
        val forcedCharge = legal.firstOrNull {
            pos.pieceAt(it.from) == 'N' &&
                (it.to == 36 || it.to == 38) &&
                !isAttackedByBlackPawn(pos.applyMove(it), it.to)
        }
        if (forcedCharge != null) {
            return AlienGuidedMove(forcedCharge.uci(), MoveCategory.BRILLIANT, "Alien Gambit · Bắt buộc lao Mã thí!!")
        }

        return null
    }

    private fun findPostSacrificeTrap(
        pos: ChessPosition,
        legal: List<ChessPosition.Move>,
        legalByUci: Map<String, ChessPosition.Move>,
        blackKingSq: Int,
        whiteKnights: Int
    ): AlienGuidedMove? {
        // A. Capture hanging/trapped Queen, Rook, or Minor piece cleanly (e.g. Nxg4 / Qxg4 / Nxh8 after Ne5+!)
        var bestFreeCap: ChessPosition.Move? = null
        var bestFreeNet = 249
        for (mv in legal) {
            val target = pos.pieceAt(mv.to)
            if (target == '.' || target.lowercaseChar() == 'p') continue
            val net = immediateCaptureNetCp(pos, mv)
            if (net > bestFreeNet) {
                bestFreeNet = net
                bestFreeCap = mv
            }
        }
        if (bestFreeCap != null) {
            return AlienGuidedMove(bestFreeCap.uci(), MoveCategory.BEST, "Alien Gambit · Bắt quân bẫy!")
        }

        // B. Knight Check Forks & Pin-Breakers (e.g. 9.Ng6+ forking Ke7+Rh8, 8.Ne5+ vs Bg4/Bf5, Nxc6+ discovered check!)
        var bestCheckMove: ChessPosition.Move? = null
        var bestCheckScore = 0
        for (mv in legal) {
            if (pos.pieceAt(mv.from) != 'N') continue
            val after = pos.applyMove(mv)
            if (!after.isInCheck(false)) continue
            if (after.legalMoves().any { it.to == mv.to }) continue // Don't walk knight into free legal capture
            if (hasExposedOwnQueenOrMate(after)) continue

            var score = 100
            // Forks enemy Queen or Rook from the checking square?
            for (targetSq in 0 until 64) {
                val tp = after.pieceAt(targetSq)
                if (tp == 'q' && isKnightStep(mv.to, targetSq)) score += 900
                if (tp == 'r' && isKnightStep(mv.to, targetSq)) score += 450
            }
            // Classic 8.Ne5+ breaking Bg4?? pin or checking Ke6/Kf7
            if (mv.to == 36 && pos.pieceAt(30) == 'b') score += 600
            if (mv.to == 46 && blackKingSq in setOf(52, 61, 62, 63) && pos.pieceAt(63) == 'r') score += 700
            if (score > bestCheckScore) {
                bestCheckScore = score
                bestCheckMove = mv
            }
        }
        if (bestCheckMove != null && bestCheckScore >= 300) {
            val uci = bestCheckMove.uci()
            val label = if (uci == "e5g6") "Alien Gambit · Chĩa Vua-Xe Ng6+!" else "Alien Gambit · Đòn chiếu bẫy!"
            return AlienGuidedMove(uci, MoveCategory.BEST, label)
        }

        // C. 8.Bc4!! Queen Pin Trap vs 7...Qd5?! (Qxc4?? 9.Ne5+ wins Queen!)
        val bc4 = legalByUci["f1c4"]
        if (bc4 != null && !pos.isInCheck(true)) {
            val afterBc4 = pos.applyMove(bc4)
            if (pos.pieceAt(35) == 'q' && pos.pieceAt(21) == 'N' &&
                !afterBc4.legalMoves().any { it.to == 26 && pieceValue(afterBc4.pieceAt(it.from)) <= 350 } &&
                !hasExposedOwnQueenOrMate(afterBc4, excludedQueenCaptureSq = 26)
            ) {
                return AlienGuidedMove("f1c4", MoveCategory.BEST, "Alien Gambit · Bẫy Bc4 bắt Hậu!!")
            }
            if (afterBc4.isInCheck(false) && isTacticallySoundNonSacCheck(pos, bc4)) {
                return AlienGuidedMove("f1c4", MoveCategory.BEST, "Alien Gambit · Chiếu Tượng Bc4+!")
            }
        }

        // D. Develop g1 Knight to f3 immediately after Nf3-Ng5-Nxf7 or Nxe4-Ng5-Nxf7!
        if (whiteKnights == 1 && pos.fullmoveNumber <= 10 && pos.pieceAt(6) == 'N' && !pos.isInCheck(true)) {
            val nf3 = legalByUci["g1f3"]
            if (nf3 != null && isSafeSetupMove(pos, nf3)) {
                return AlienGuidedMove("g1f3", MoveCategory.BEST, "Chỉ dẫn Alien Gambit")
            }
        }

        // E. King Hunt vs stranded Black King on e6/e7 (Qe2!! aligning down e-file, g2g4 vs Bf5, Ne5+ safe check)
        if (blackKingSq == 44 || blackKingSq == 52) {
            legalByUci["d1e2"]?.let { mv ->
                if (pos.pieceAt(28) == '.' && pos.pieceAt(20) == '.' && isTacticallySoundNonSacCheck(pos, mv)) {
                    return AlienGuidedMove("d1e2", MoveCategory.BEST, "Alien Gambit · Săn Vua e6 bằng Qe2!")
                }
            }
            if (pos.pieceAt(37) == 'b' && pos.pieceAt(26) == 'B') {
                legalByUci["g2g4"]?.let { mv ->
                    if (isTacticallySoundNonSacCheck(pos, mv)) {
                        return AlienGuidedMove("g2g4", MoveCategory.BEST, "Alien Gambit · Đuổi Tượng g4! săn Vua")
                    }
                }
            }
        }
        if (bestCheckMove != null && bestCheckMove.to == 36) {
            return AlienGuidedMove(bestCheckMove.uci(), MoveCategory.BEST, "Alien Gambit · Đòn chiếu bẫy Ne5+!")
        }
        return null
    }

    /**
     * When off-book and outside fixed early traps, boosts Stockfish candidates (within <= 85cp of #1)
     * that keep up Witty_Alien / Mikhail Tal attacking pressure (checks, king-ring pressure, sound sacrifices,
     * active piece/pawn storm, avoiding premature Queen trades or passive retreats).
     */
    private fun chooseTalAttackSuggestion(
        pos: ChessPosition,
        suggestions: List<MoveSuggestion>
    ): List<MoveSuggestion> {
        if (suggestions.size <= 1) return suggestions
        val top = suggestions.first()
        val topScore = MoveQualityClassifier.scoreForSideToMove(pos, top.evaluation) ?: return suggestions
        if (topScore >= 90_000 || topScore >= 300) return suggestions

        val blackKingSq = pos.kingSquare(false)
        if (blackKingSq < 0) return suggestions
        val bkRank = blackKingSq shr 3
        val bkFile = blackKingSq and 7

        var bestChoice = top
        var bestTotalScore = Int.MIN_VALUE

        for (cand in suggestions) {
            val candScore = MoveQualityClassifier.scoreForSideToMove(pos, cand.evaluation) ?: continue
            if (candScore < 0 && cand.evaluation?.type == EvalType.MATE) continue
            val evalDelta = candScore - topScore // <= 0 relative to Stockfish #1
            if (evalDelta < -85) continue

            val mv = pos.parseUciMove(cand.move) ?: continue
            val after = pos.applyMove(mv)
            val movedPiece = pos.pieceAt(mv.from)
            val capturedPiece = pos.pieceAt(mv.to)

            var bonus = 0
            if (after.isInCheck(false)) bonus += 135
            if (MoveQualityClassifier.isSacrifice(pos, cand.move) && evalDelta >= -65) bonus += 90

            val distToKing = maxOf(abs((mv.to shr 3) - bkRank), abs((mv.to and 7) - bkFile))
            if (capturedPiece != '.' && distToKing <= 1) bonus += 80

            // King-ring attack delta (count White-attacked squares in the 3x3 ring around Black's King)
            var ringBefore = 0
            var ringAfter = 0
            for (dr in -1..1) {
                for (df in -1..1) {
                    val rr = bkRank + dr
                    val ff = bkFile + df
                    if (rr in 0..7 && ff in 0..7) {
                        val sq = rr * 8 + ff
                        if (pos.isAttackedBy(sq, byWhite = true)) ringBefore++
                        if (after.isAttackedBy(sq, byWhite = true)) ringAfter++
                    }
                }
            }
            if (ringAfter > ringBefore) bonus += (ringAfter - ringBefore) * 32

            if (movedPiece != 'K' && movedPiece != 'P') {
                val d0 = abs((mv.from shr 3) - bkRank) + abs((mv.from and 7) - bkFile)
                val d1 = abs((mv.to shr 3) - bkRank) + abs((mv.to and 7) - bkFile)
                if (d1 < d0) bonus += (d0 - d1).coerceAtMost(3) * 16
            }
            if (movedPiece == 'P' && abs((mv.to and 7) - bkFile) <= 2 && (mv.to shr 3) > (mv.from shr 3)) {
                bonus += 24
            }
            // Never willingly trade Queens down material in the Alien Gambit!
            if (capturedPiece == 'q' && topScore < 150) bonus -= 120
            // Slight preference for castling King to safety if Stockfish evaluates similarly
            if (cand.move == "e1g1" || cand.move == "e1c1") bonus += 35

            val total = evalDelta + bonus
            if (total > bestTotalScore) {
                bestTotalScore = total
                bestChoice = cand
            }
        }

        if (bestChoice.move == top.move) return suggestions
        val tagged = bestChoice.copy(
            reason = bestChoice.reason ?: "Alien Gambit · Tấn công Vua!"
        )
        return listOf(tagged) + suggestions.filter { it.move != tagged.move }
    }

    private fun pieceValue(ch: Char): Int = when (ch.lowercaseChar()) {
        'p' -> 100
        'n', 'b' -> 300
        'r' -> 500
        'q' -> 900
        'k' -> 20_000
        else -> 0
    }

    private fun isKnightStep(sq1: Int, sq2: Int): Boolean {
        val dr = abs((sq1 shr 3) - (sq2 shr 3))
        val df = abs((sq1 and 7) - (sq2 and 7))
        return (dr == 1 && df == 2) || (dr == 2 && df == 1)
    }

    private fun immediateCaptureNetCp(pos: ChessPosition, mv: ChessPosition.Move): Int {
        val capVal = pieceValue(pos.pieceAt(mv.to))
        val movedVal = pieceValue(pos.pieceAt(mv.from))
        val after = pos.applyMove(mv)
        if (after.legalMoves().any { after.applyMove(it).isCheckmate() }) return -90_000
        val recaptures = after.legalMoves().filter { it.to == mv.to }
        if (recaptures.isEmpty()) return capVal
        return recaptures.minOf { bm ->
            val recapPieceVal = pieceValue(after.pieceAt(bm.from))
            val afterB = after.applyMove(bm)
            if (afterB.legalMoves().any { it.to == mv.to }) {
                capVal - maxOf(0, movedVal - recapPieceVal)
            } else {
                capVal - movedVal
            }
        }
    }

    private fun hasExposedOwnQueenOrMate(
        afterWhite: ChessPosition,
        excludedQueenCaptureSq: Int = -1
    ): Boolean {
        for (bm in afterWhite.legalMoves()) {
            val afterBlack = afterWhite.applyMove(bm)
            if (afterBlack.isCheckmate()) return true
            if (afterWhite.pieceAt(bm.to) == 'Q' && !(bm.to == excludedQueenCaptureSq && afterWhite.pieceAt(bm.from) == 'q')) {
                val queenSaved = afterBlack.legalMoves().any { it.to == bm.to } &&
                    pieceValue(afterWhite.pieceAt(bm.from)) >= 900
                if (!queenSaved) return true
            }
        }
        return false
    }

    private fun isTacticallySoundNonSacCheck(pos: ChessPosition, mv: ChessPosition.Move): Boolean {
        val after = pos.applyMove(mv)
        if (after.isCheckmate()) return true
        if (hasExposedOwnQueenOrMate(after)) return false
        val movedVal = pieceValue(pos.pieceAt(mv.from))
        val capVal = pieceValue(pos.pieceAt(mv.to))
        for (bm in after.legalMoves()) {
            if (bm.to != mv.to) continue
            val attackerVal = pieceValue(after.pieceAt(bm.from))
            val canRecap = after.applyMove(bm).legalMoves().any { it.to == mv.to }
            val netLoss = (movedVal - capVal) - if (canRecap) attackerVal else 0
            if (netLoss > 80) return false
        }
        return true
    }

    private fun isSafeAlienLaunchpad(pos: ChessPosition, mv: ChessPosition.Move): Boolean {
        val after = pos.applyMove(mv)
        val dst = mv.to
        if (!after.isAttackedBy(dst, byWhite = false)) return true
        // Safe against Black Queen (e.g. Qd8/Qa5) as long as White defends dst (e.g. Bc1 defends g5!)
        return !isAttackedByBlackNonQueen(after, dst) && after.isAttackedBy(dst, byWhite = true)
    }

    private fun isSafeSetupMove(pos: ChessPosition, mv: ChessPosition.Move): Boolean {
        val movedPiece = pos.pieceAt(mv.from)
        val captured = pos.pieceAt(mv.to)
        val after = pos.applyMove(mv)
        val dst = mv.to
        if (!after.isAttackedBy(dst, byWhite = false)) return true
        if (movedPiece == 'P') {
            // Pawn push like d2-d4 in Caro-Kann/French/Queen's pawn is good Whenever White defends d4!
            return captured != '.' || after.isAttackedBy(dst, byWhite = true)
        }
        // Minor piece (Nf3, Nc3, Nxe4, Bc4): don't walk into a Black pawn attack; allow if defended or capturing equal
        if (isAttackedByBlackPawn(after, dst)) return false
        return captured != '.' || after.isAttackedBy(dst, byWhite = true) || !isAttackedByBlackNonQueen(after, dst)
    }

    private fun isAttackedByBlackPawn(pos: ChessPosition, sq: Int): Boolean {
        val r = sq shr 3
        val f = sq and 7
        if (r + 1 <= 7) {
            if (f - 1 >= 0 && pos.pieceAt((r + 1) * 8 + (f - 1)) == 'p') return true
            if (f + 1 < 8 && pos.pieceAt((r + 1) * 8 + (f + 1)) == 'p') return true
        }
        return false
    }

    private fun isAttackedByBlackNonQueen(pos: ChessPosition, sq: Int): Boolean {
        if (isAttackedByBlackPawn(pos, sq)) return true
        val r = sq shr 3
        val f = sq and 7

        val knightDeltas = arrayOf(
            intArrayOf(-2, -1), intArrayOf(-2, 1), intArrayOf(-1, -2), intArrayOf(-1, 2),
            intArrayOf(1, -2), intArrayOf(1, 2), intArrayOf(2, -1), intArrayOf(2, 1)
        )
        for (d in knightDeltas) {
            val nr = r + d[0]
            val nf = f + d[1]
            if (nr in 0..7 && nf in 0..7 && pos.pieceAt(nr * 8 + nf) == 'n') return true
        }

        for (dr in -1..1) {
            for (df in -1..1) {
                if (dr == 0 && df == 0) continue
                val nr = r + dr
                val nf = f + df
                if (nr in 0..7 && nf in 0..7 && pos.pieceAt(nr * 8 + nf) == 'k') return true
            }
        }

        val ortho = arrayOf(intArrayOf(-1, 0), intArrayOf(1, 0), intArrayOf(0, -1), intArrayOf(0, 1))
        for (d in ortho) {
            var nr = r + d[0]
            var nf = f + d[1]
            while (nr in 0..7 && nf in 0..7) {
                val p = pos.pieceAt(nr * 8 + nf)
                if (p != '.') {
                    if (p == 'r') return true
                    break
                }
                nr += d[0]
                nf += d[1]
            }
        }

        val diag = arrayOf(intArrayOf(-1, -1), intArrayOf(-1, 1), intArrayOf(1, -1), intArrayOf(1, 1))
        for (d in diag) {
            var nr = r + d[0]
            var nf = f + d[1]
            while (nr in 0..7 && nf in 0..7) {
                val p = pos.pieceAt(nr * 8 + nf)
                if (p != '.') {
                    if (p == 'b') return true
                    break
                }
                nr += d[0]
                nf += d[1]
            }
        }
        return false
    }
}
