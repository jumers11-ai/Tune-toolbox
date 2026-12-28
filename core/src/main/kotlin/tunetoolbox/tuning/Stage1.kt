package tunetoolbox.tuning

/**
 * Planowanie „Stage 1": podniesienie ograniczników dawki i celu doładowania wedle gotowego nastawienia.
 *
 * Port z projektu ECU tuner (moduł `stage1`, MIT). Model liczbowy jest przeniesiony jeden do jednego: te same
 * stałe, ten sam szacunek masy powietrza, ten sam dolny próg współczynnika nadmiaru powietrza.
 *
 * # Co to właściwie liczy
 *
 * Mapa dawki to ogranicznik: mówi, ile paliwa sterownik **najwyżej** wtryśnie. Podniesienie jej bez pokrycia w
 * powietrzu daje dym i temperaturę, a nie moc. Dlatego ten planer:
 *
 * 1. bierze cel dawki i doładowania z [Engine] wedle wybranego nastawienia,
 * 2. szacuje masę powietrza na suw z równania gazu doskonałego (napełnienie 0,9, ładunek 40 °C),
 * 3. przycina **każdą komórkę** do mniejszej z dwóch wartości: celu dla tych obrotów i dawki, którą pokrywa
 *    powietrze przy dolnym progu współczynnika nadmiaru powietrza (1,18 przy momencie maksymalnym, 1,30 przy
 *    maksymalnych obrotach),
 * 4. zachowuje kształt każdej mapy i **nigdy nie obniża komórki** (poza celowym przycięciem ograniczników
 *    momentu do plateau),
 * 5. zgłasza, co z tego wyszło: współczynnik nadmiaru powietrza w szczycie, szacowany moment i ostrzeżenia.
 *
 * # Czego ten planer nie wie
 *
 * Nie wie nic o stanie konkretnego silnika, o sprzęgle, o skrzyni ani o tym, czy wtryskiwacze są zużyte.
 * Wyliczenia są **kalibracyjne** — nie były sprawdzane ani na hamowni, ani na drodze. Plan jest propozycją do
 * obejrzenia, nie gotowym plikiem: dlatego [plan] niczego nie zapisuje, a [apply] jest osobnym krokiem.
 */
object Stage1 {

    /** Gotowe nastawienia. */
    enum class Preset(val label: String, val description: String) {
        Stage1(
            "Stage 1",
            "Cel dawki i doładowania z tabeli silnika — najłagodniejszy wariant.",
        ),
        Stage2(
            "Stage 2",
            "Dawka około +45 % wobec fabrycznej, doładowanie +50 mbar, czas wtrysku +2 %, " +
                "ograniczniki momentu przycięte do plateau. Z pliku odniesienia Passata.",
        ),
        Stage3(
            "Stage 3",
            "Dawka około +55 % wobec fabrycznej, cel doładowania +10 %. Z drabinki pliku 038906019EK.",
        ),
        Measured(
            "Zmierzone",
            "Mediany ze 155–196 prawdziwych plików Stage 1/2/3: ogranicznik dymienia +19–20 %, " +
                "ogranicznik momentu +30 %, życzenie kierowcy +10 %, N75 i czas wtrysku bez zmian.",
        ),
        Max(
            "Maksimum",
            "Dawka do sufitu wtryskiwaczy, doładowanie do sufitu sprężarki. Najdalej, jak pozwala tabela.",
        ),
        Smoky(
            "Dymny",
            "Bogaty współczynnik nadmiaru powietrza (1,08) i cel doładowania niżej o 300 mbar. " +
                "Charakter, nie moc — i widać to z rury.",
        ),
        Custom(
            "Własne",
            "Twoja dawka i doładowanie, przycięte do sufitów z tabeli silnika.",
        ),
    }

    /** Rola mapy w planie — po nazwie, bo adres sam z siebie nic nie mówi. */
    enum class Role { Fuel, Boost, BoostLimit, N75, Duration }

    private class RoleRule(val role: Role, val cap: String?, val test: Regex)

    private val ROLES = listOf(
        RoleRule(
            Role.Fuel, "fuel",
            Regex("^(driver wish|torque limiter|smoke limiter|IQ by MAP limiter)$", RegexOption.IGNORE_CASE),
        ),
        RoleRule(Role.Fuel, "fuel", Regex("drivers wish limiter line", RegexOption.IGNORE_CASE)),
        RoleRule(Role.Boost, "boost", Regex("^boost target map", RegexOption.IGNORE_CASE)),
        RoleRule(
            Role.BoostLimit, "boostCeiling",
            Regex("^boost limit map$|^limit of overboost protection", RegexOption.IGNORE_CASE),
        ),
        RoleRule(Role.N75, null, Regex("^N75 duty cycle$", RegexOption.IGNORE_CASE)),
        RoleRule(Role.Duration, null, Regex("^injector duration \\d+$", RegexOption.IGNORE_CASE)),
    )

    private fun roleOf(name: String): RoleRule? = ROLES.firstOrNull { it.test.containsMatchIn(name) }

    /** Wyliczone cele dla tego silnika i nastawienia. */
    class Targets(
        val engine: Engine,
        val preset: Preset,
        /** Cel dawki (mg/wtrysk). */
        val fuel: Double,
        /** Sufit dawki — ile dają wtryskiwacze. */
        val cap: Double,
        /** Cel doładowania (mbar bezwzględne). */
        val boost: Double,
        /** Sufit doładowania. */
        val ceiling: Double,
        val stockIq: Double?,
        val displacementCc: Double,
        val cylinders: Int,
        val torqueRpm: Double,
        val redlineRpm: Double,
        /** Ile niutonometrów na miligram dawki — z danych fabrycznych. */
        val nmPerMg: Double,
        /** Plateau dla ograniczników momentu; null, gdy nastawienie go nie używa. */
        val torquePlateau: Double?,
    ) {
        /** O ile procent dawka rośnie wobec fabrycznej; null, gdy fabrycznej nie znamy. */
        val fuelGainPercent: Double?
            get() = stockIq?.takeIf { it > 0 }?.let { (fuel / it - 1) * 100 }
    }

    /** Jedna mapa w planie: co się z nią stanie. */
    class Item(
        val name: String,
        val role: Role,
        val address: Int,
        /** Szczyt mapy przed zmianą (wartość fizyczna). */
        val peak: Double,
        /** Szczyt po zmianie. */
        val newPeak: Double,
        val factor: Double,
        val changedCells: Int,
        val cap: Double?,
        /** Najmniejszy współczynnik nadmiaru powietrza w tej mapie po zmianie; null poza mapami dawki. */
        val lambda: Double?,
        /** Szacowany moment ze szczytu dawki; null poza mapami dawki. */
        val torqueNm: Double?,
        /** Komórki do zapisania: przesunięcie → nowa surowa wartość. */
        internal val cells: List<IntArray>,
    )

    /** Mapa pominięta i powód. */
    class Skipped(val name: String, val role: Role, val address: Int, val peak: Double, val why: String)

    /** Podsumowanie liczbowe planu — to, co trzeba zobaczyć przed zapisem. */
    class Review(
        /** Masa powietrza na suw przy celu doładowania i obrotach momentu maksymalnego. */
        val airMgPerStroke: Double,
        /** Współczynnik nadmiaru powietrza przy celu dawki. */
        val lambda: Double,
        /** Szacowany moment przy celu dawki. */
        val torqueNm: Double,
        /** Krzywa dawki w dwóch punktach: moment maksymalny i maksymalne obroty. */
        val fuelCurve: List<CurvePoint>,
    )

    class CurvePoint(val rpm: Double, val fuel: Double, val lambda: Double)

    class Plan(
        val targets: Targets,
        val items: List<Item>,
        val skipped: List<Skipped>,
        val notes: List<String>,
        val review: Review,
    ) {
        val changedCells: Int get() = items.sumOf { it.changedCells }
        val isEmpty: Boolean get() = items.isEmpty()

        val summary: String
            get() = if (isEmpty) "Nic do zmiany: każdy pasujący ogranicznik jest już na poziomie celu albo wyżej."
            else "Do zmiany: ${items.size} map, $changedCells komórek."
    }

    /** Co planer ma ruszać poza mapami dawki i doładowania. */
    class Options(
        val preset: Preset = Preset.Stage1,
        /** Czy podnosić wypełnienie zaworu N75. */
        val n75: Boolean = true,
        /** Czy podnosić czas wtrysku. */
        val duration: Boolean = true,
        /** Własny cel dawki — tylko dla [Preset.Custom]. */
        val customFuel: Double? = null,
        /** Własny cel doładowania — tylko dla [Preset.Custom]. */
        val customBoost: Double? = null,
    )

    // ------------------------------------------------------------------- model fizyczny

    /**
     * Masa powietrza na suw (mg) z równania gazu doskonałego: ciśnienie bezwzględne, ładunek 40 °C,
     * napełnienie 0,9.
     */
    fun airMgPerStroke(rpm: Double, boostMbar: Double, cc: Double, cylinders: Int): Double {
        val p = maxOf(200.0, boostMbar) * 100          // mbar bezwzględne → Pa
        val t = 273.15 + 40
        val rho = p / (287.05 * t)                     // kg/m3
        val vcyl = (cc / maxOf(1, cylinders)) * 1e-6   // m3
        return rho * vcyl * 0.9 * 1e6                  // mg/suw
    }

    /** Współczynnik nadmiaru powietrza przy tej dawce i tej masie powietrza. */
    fun lambdaAt(iqMg: Double, airMg: Double): Double =
        if (iqMg > 0) airMg / (iqMg * 14.5) else Double.POSITIVE_INFINITY

    /** Dolny próg współczynnika: 1,18 przy momencie maksymalnym, 1,30 przy maksymalnych obrotach. */
    fun lambdaFloor(rpm: Double, t: Targets): Double {
        val span = maxOf(1.0, t.redlineRpm - t.torqueRpm)
        val x = ((rpm - t.torqueRpm) / span).coerceIn(0.0, 1.0)
        return 1.18 + 0.12 * x
    }

    /** Cel dawki dla tych obrotów: cel nastawienia, łagodnie opadający za momentem maksymalnym. */
    fun fuelCurve(rpm: Double, t: Targets): Double {
        if (rpm <= t.torqueRpm) return t.fuel
        val per = (rpm - t.torqueRpm) / 100 * 0.004    // 0,4 % na 100 obr/min
        return t.fuel * maxOf(0.9, 1 - per)
    }

    /**
     * Cele dla silnika i nastawienia.
     *
     * @return null, gdy z danych tego silnika nie da się policzyć celu.
     */
    fun targetsFor(engine: Engine, preset: Preset, customFuel: Double? = null, customBoost: Double? = null): Targets? {
        val stock = engine.stockIq
        var fuel = engine.fuelTarget ?: stock?.times(1.15) ?: return null
        var cap = engine.fuelCap ?: (fuel * 1.15)
        var boost = engine.boostTarget ?: 2000.0
        val ceiling = engine.boostCeiling ?: (boost + 150)
        val cc = engine.displacementCc ?: 1896.0
        val cyl = engine.cylinders ?: 4
        val torqueRpm = engine.torqueRpm ?: 1900.0
        val redline = engine.redlineRpm ?: 4700.0
        var plateau: Double? = null

        // Dawka fabryczna, gdy nie podano jej wprost: cel dzielony przez typowy przyrost Stage 1.
        val base = stock ?: (fuel / 1.23)

        when (preset) {
            Preset.Max -> {
                fuel = cap
                boost = ceiling
            }
            Preset.Stage3 -> {
                fuel = minOf(cap, base * 1.55)
                boost = minOf(ceiling, boost * 1.10)
                plateau = Math.round(fuel * 0.93 * 10) / 10.0
            }
            Preset.Stage2 -> {
                fuel = minOf(cap, base * 1.45)
                boost = minOf(ceiling, boost + 50)
                plateau = Math.round(fuel * 0.93 * 10) / 10.0
            }
            Preset.Measured -> {
                fuel = minOf(cap, base * 1.20)
            }
            Preset.Smoky -> {
                boost = maxOf(1200.0, boost - 300)
                fuel = minOf(cap, airMgPerStroke(torqueRpm, boost, cc, cyl) / (14.5 * 1.08))
            }
            Preset.Custom -> {
                if (customFuel != null && customFuel.isFinite()) {
                    fuel = minOf(cap, maxOf(stock ?: 0.0, customFuel))
                }
                if (customBoost != null && customBoost.isFinite()) {
                    boost = minOf(ceiling, maxOf(1000.0, customBoost))
                }
            }
            Preset.Stage1 -> Unit
        }

        val nmPerMg = if (engine.stockNm != null && stock != null && stock > 0) engine.stockNm / stock else 5.0

        return Targets(
            engine = engine,
            preset = preset,
            fuel = fuel,
            cap = cap,
            boost = boost,
            ceiling = ceiling,
            stockIq = stock,
            displacementCc = cc,
            cylinders = cyl,
            torqueRpm = torqueRpm,
            redlineRpm = redline,
            nmPerMg = nmPerMg,
            torquePlateau = plateau,
        )
    }

    /**
     * 99. percentyl zamiast maksimum.
     *
     * Czemu nie zwykłe maksimum: część ograniczników niesie kilka komórek z wartościami rzędu setek w mapie o
     * zakresie kilkudziesięciu (resztki po osiach albo celowe wartości skrajne). Jedna taka komórka jako
     * „szczyt" zablokowałaby przeliczenie całej mapy.
     */
    private fun robustPeak(values: DoubleArray): Double {
        if (values.isEmpty()) return 0.0
        val sorted = values.sortedArray()
        return sorted[minOf(sorted.size - 1, (sorted.size * 0.99).toInt())]
    }

    /** Która oś wygląda na obroty — tylko do rozkładania celu dawki po obrotach. */
    private fun rpmAxis(image: ByteArray, m: TuneMap): Pair<Boolean, DoubleArray>? {
        fun looks(vals: DoubleArray): Boolean {
            if (vals.size < 2) return false
            return vals.all { it >= 250 && it <= 8000 }
        }
        val xs = m.xAxis(image)
        if (looks(xs)) return true to xs
        val ys = m.yAxis(image)
        if (looks(ys)) return false to ys
        return null
    }

    /**
     * Układa plan. **Nic nie zapisuje** — to osobny krok ([apply]).
     *
     * @param maps mapy wsadu; brane pod uwagę są tylko nazwane (rola wynika z nazwy).
     */
    fun plan(image: ByteArray, maps: List<TuneMap>, engine: Engine, options: Options = Options()): Plan? {
        val t = targetsFor(engine, options.preset, options.customFuel, options.customBoost) ?: return null
        val items = ArrayList<Item>()
        val skipped = ArrayList<Skipped>()
        val notes = ArrayList<String>()
        val capFor = mapOf("fuel" to t.cap, "boost" to t.boost, "boostCeiling" to t.ceiling)
        val airAtTarget = airMgPerStroke(t.torqueRpm, t.boost, t.displacementCc, t.cylinders)

        for (m in maps) {
            if (m.name.isBlank() || !m.fitsIn(image.size)) continue
            val rule = roleOf(m.name) ?: continue
            if (rule.role == Role.N75 && !options.n75) continue
            if (rule.role == Role.Duration && !options.duration) continue

            val n = m.cellCount
            val all = DoubleArray(n) { m.realAt(image, it) }
            val peakHi = all.maxOrNull() ?: continue
            if (!peakHi.isFinite()) continue
            val peak = robustPeak(all)
            if (!peak.isFinite() || peak <= 0) continue

            if (rule.role == Role.Boost && t.preset == Preset.Stage2) continue

            // Mapa dawki ze szczytem powyżej ~90 to mapa procentowa (życzenie kierowcy itp.) — zostawiamy.
            if (rule.role == Role.Fuel && peak > 90) {
                skipped.add(Skipped(m.name, rule.role, m.address, peak, "mapa procentowa, nie dawka"))
                continue
            }

            var cap: Double? = rule.cap?.let { capFor[it] }
            val isTorque = Regex("torque limiter", RegexOption.IGNORE_CASE).containsMatchIn(m.name)
            val isDriverWish = Regex("driver wish", RegexOption.IGNORE_CASE).containsMatchIn(m.name)

            var factor = when (rule.role) {
                Role.Fuel -> (t.fuel / peak).coerceIn(1.0, 1.45)
                Role.Boost -> (t.boost / peak).coerceIn(1.0, 1.35)
                Role.BoostLimit -> (t.ceiling / peak).coerceIn(1.0, 1.20)
                Role.N75 -> if (t.preset == Preset.Measured) 1.0 else 1.05
                Role.Duration ->
                    if (t.preset == Preset.Stage2 || t.preset == Preset.Stage3) 1.02
                    else if (t.preset == Preset.Measured) 1.0
                    else 1.05
            }

            if (rule.role == Role.Fuel && isTorque && t.torquePlateau != null) cap = t.torquePlateau
            // Zmierzone: ograniczniki momentu mają własne +30 % (nie są karmione celem dymienia),
            // życzenie kierowcy +10 %, N75 i czas wtrysku bez zmian.
            if (rule.role == Role.Fuel && isTorque && t.preset == Preset.Measured) {
                factor = 1.30
                cap = 95.0
            }
            if (rule.role == Role.Fuel && isDriverWish && t.preset == Preset.Measured) {
                factor = 1.08
                cap = 100.0
            }
            if (rule.role == Role.Fuel && Regex("IQ by MAP", RegexOption.IGNORE_CASE).containsMatchIn(m.name) &&
                t.preset == Preset.Stage2
            ) {
                cap = t.fuel * 1.08
            }
            if (rule.role == Role.BoostLimit && t.preset == Preset.Stage2) {
                cap = minOf(cap ?: Double.MAX_VALUE, t.boost + 35)
            }

            val lowers = t.torquePlateau != null && cap == t.torquePlateau && peakHi > cap!! + 1e-6
            if (factor <= 1.0005 && !lowers) {
                skipped.add(Skipped(m.name, rule.role, m.address, peak, "już na poziomie celu albo wyżej"))
                continue
            }

            val rpmA = if (rule.role == Role.Fuel) rpmAxis(image, m) else null
            val cells = ArrayList<IntArray>(n)
            var newPeak = Double.NEGATIVE_INFINITY
            var changed = 0
            var worstLambda = 0.0

            for (k in 0 until n) {
                val off = m.cellOffset(k)
                val raw = TuneMap.u16(image, off)
                val cur = m.realOf(raw)

                // Komórki skrajne (kilkukrotnie poza zakresem mapy) zostają nietknięte — patrz robustPeak.
                if (Math.abs(cur) > Math.abs(peak) * 3 + 0.5) {
                    cells.add(intArrayOf(off, raw))
                    continue
                }

                var v = cur * factor
                val isPlateau = t.torquePlateau != null && isTorque
                val noTarget = t.preset == Preset.Measured && (isTorque || isDriverWish)

                if (rule.role == Role.Fuel && !isPlateau && !noTarget) {
                    var rpm = 0.0
                    if (rpmA != null) {
                        val row = k / m.nx
                        val col = k % m.nx
                        val idx = if (rpmA.first) col else row
                        rpm = rpmA.second.getOrElse(minOf(idx, rpmA.second.size - 1)) { 0.0 }
                    }
                    val tgt = if (rpm > 0) fuelCurve(rpm, t) else t.fuel
                    val lf = if (rpm > 0) lambdaFloor(rpm, t) else 1.18
                    val air = if (rpm > 0) airMgPerStroke(rpm, t.boost, t.displacementCc, t.cylinders) else airAtTarget
                    val airCap = air / (14.5 * lf)
                    // tylko w górę
                    v = maxOf(cur, minOf(v, tgt, airCap))
                }

                if (cap != null) v = minOf(v, cap!!)

                val nr = m.rawOf(v)
                cells.add(intArrayOf(off, nr))
                if (nr != raw) changed++
                val nv = m.realOf(nr)
                if (nv > newPeak) newPeak = nv
                val nlam = lambdaAt(nv, airAtTarget)
                if (nlam < worstLambda || worstLambda == 0.0) worstLambda = nlam
            }

            if (changed == 0) {
                skipped.add(Skipped(m.name, rule.role, m.address, peak, "wszystko przycięte sufitem"))
                continue
            }

            items.add(
                Item(
                    name = m.name,
                    role = rule.role,
                    address = m.address,
                    peak = peak,
                    newPeak = newPeak,
                    factor = factor,
                    changedCells = changed,
                    cap = cap,
                    lambda = if (rule.role == Role.Fuel) worstLambda else null,
                    torqueNm = if (rule.role == Role.Fuel) newPeak * t.nmPerMg else null,
                    cells = cells,
                ),
            )
        }

        if (items.isEmpty()) {
            notes.add("Każdy pasujący ogranicznik jest już na poziomie celu albo wyżej.")
        }
        if (t.fuel > t.cap + 1e-6) {
            notes.add("Cel dawki wychodzi poza sufit wtryskiwaczy — przycięty do %.1f mg.".format(t.cap))
        }
        if (t.boost > t.ceiling + 1e-6) {
            notes.add("Cel doładowania wychodzi poza sufit sprężarki — przycięty do %.0f mbar.".format(t.ceiling))
        }
        val lamPeak = lambdaAt(t.fuel, airAtTarget)
        if (lamPeak < 1.15) {
            notes.add(
                ("Współczynnik nadmiaru powietrza w szczycie wyszedłby %.2f — poniżej progu 1,15. " +
                    "To znaczy dym i temperatura spalin, nie moc: zmniejsz cel dawki.").format(lamPeak),
            )
        }
        val turbo = MapTools.turboCheck(t.engine.turbo, t.boost)
        if (turbo.known && !turbo.ok) {
            notes.add(
                "Cel doładowania %.0f mbar wychodzi poza zgrubną kopertę sprężarki %s (około %.0f mbar)."
                    .format(t.boost, turbo.turbo, turbo.maxBoostMbar ?: 0.0),
            )
        }

        val review = Review(
            airMgPerStroke = airAtTarget,
            lambda = lamPeak,
            torqueNm = t.fuel * t.nmPerMg,
            fuelCurve = listOf(t.torqueRpm, t.redlineRpm).map { r ->
                val f = fuelCurve(r, t)
                CurvePoint(r, f, lambdaAt(f, airMgPerStroke(r, t.boost, t.displacementCc, t.cylinders)))
            },
        )

        return Plan(t, items, skipped, notes, review)
    }

    /**
     * Zapisuje plan do wsadu.
     *
     * @return ile komórek zapisano.
     */
    fun apply(image: ByteArray, plan: Plan): Int {
        var n = 0
        for (item in plan.items) {
            for (c in item.cells) {
                TuneMap.setU16(image, c[0], c[1])
                n++
            }
        }
        return n
    }
}
