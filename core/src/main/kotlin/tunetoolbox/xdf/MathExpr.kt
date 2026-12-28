package tunetoolbox.xdf

/**
 * Przeliczanie wzoru `MATH equation` z pliku XDF na mnożnik i offset.
 *
 * Edytor map przelicza surową liczbę na fizyczną jednym mnożeniem i dodaniem (`wartość = surowa * mnożnik +
 * offset`), bo tak samo musi umieć wrócić z wartości na surową przy zapisie. TunerPro dopuszcza dowolny wzór,
 * więc wzór trzeba sprawdzić: czy jest funkcją liniową `X`.
 *
 * Metoda jest ta sama, co w OpenTune (`xdf/math.rs`): wzór jest **próbkowany** w pięciu punktach. Jeśli
 * wszędzie zachowuje się jak funkcja afiniczna, mnożnik to `f(1) - f(0)`, a offset to `f(0)`. Jeśli nie —
 * wynik mówi o tym wprost, a mapa importuje się bez przeliczania (mnożnik 1, offset 0) z ostrzeżeniem.
 * Zgadnięty mnożnik byłby gorszy: pokazywałby sensownie wyglądające, a nieprawdziwe wartości.
 */
sealed class LinearFit {
    /** Wzór jest afiniczny: `wartość = surowa * factor + offset`. */
    data class Linear(val factor: Double, val offset: Double) : LinearFit()

    /** Wzór się policzył, ale nie jest funkcją liniową (np. `X*X`, pierwiastek). */
    data object NonLinear : LinearFit()

    /** Wzoru nie dało się policzyć (nieznany token, zła składnia). */
    data object Unparsable : LinearFit()
}

object MathExpr {

    /** Punkty próbkowania — te same, co w OpenTune. */
    private val SAMPLES = doubleArrayOf(0.0, 1.0, 2.0, -3.0, 7.5)

    /** Mnożnik i offset ze wzoru TunerPro, albo powód, dla którego ich nie ma. */
    fun linearFrom(equation: String): LinearFit {
        val ys = DoubleArray(SAMPLES.size)
        for ((i, x) in SAMPLES.withIndex()) {
            val y = eval(equation, x) ?: return LinearFit.Unparsable
            // Wynik spoza liczb (pierwiastek z liczby ujemnej, dzielenie dające nieskończoność) znaczy, że wzór
            // jest policzalny, ale nie jest funkcją afiniczną na całym zakresie — czyli nieliniowy, a nie
            // niezrozumiały. Rozróżnienie jest po to, żeby ostrzeżenie mówiło prawdę.
            if (!y.isFinite()) return LinearFit.NonLinear
            ys[i] = y
        }
        val offset = ys[0]
        val factor = ys[1] - ys[0]
        for ((i, x) in SAMPLES.withIndex()) {
            val want = factor * x + offset
            val tol = 1e-9 + 1e-6 * maxOf(kotlin.math.abs(ys[i]), kotlin.math.abs(want))
            if (kotlin.math.abs(ys[i] - want) > tol) return LinearFit.NonLinear
        }
        return LinearFit.Linear(factor, offset)
    }

    /**
     * Liczy wzór dla danego `X`. null, gdy wzoru nie da się policzyć.
     *
     * Pusty wzór i `(null)` (tak TunerPro zapisuje brak wzoru) znaczą „bez przeliczania", czyli `X`.
     */
    fun eval(equation: String, x: Double): Double? {
        val t = equation.trim()
        if (t.isEmpty() || t.equals("(null)", true) || t.equals("null", true)) return x
        return try {
            val p = Parser(t, x)
            val v = p.expr()
            p.skipWs()
            if (!p.atEnd) null else v
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Rekurencyjny parser wyrażeń: `+ - * / ^`, nawiasy, liczby dziesiętne i szesnastkowe (`0x10`),
     * zmienna `X` oraz garść funkcji, których XDF-y z sieci używają.
     */
    private class Parser(private val s: String, private val x: Double) {
        private var i = 0
        val atEnd: Boolean get() = i >= s.length

        fun skipWs() {
            while (i < s.length && s[i].isWhitespace()) i++
        }

        /** suma: term (('+'|'-') term)* */
        fun expr(): Double {
            var v = term()
            while (true) {
                skipWs()
                if (atEnd) return v
                when (s[i]) {
                    '+' -> { i++; v += term() }
                    '-' -> { i++; v -= term() }
                    else -> return v
                }
            }
        }

        /** iloczyn: power (('*'|'/'|'%') power)* */
        private fun term(): Double {
            var v = power()
            while (true) {
                skipWs()
                if (atEnd) return v
                when (s[i]) {
                    '*' -> { i++; v *= power() }
                    '/' -> {
                        i++
                        val d = power()
                        if (d == 0.0) throw ArithmeticException("dzielenie przez zero")
                        v /= d
                    }
                    '%' -> {
                        i++
                        val d = power()
                        if (d == 0.0) throw ArithmeticException("reszta z dzielenia przez zero")
                        v %= d
                    }
                    else -> return v
                }
            }
        }

        /** potęga: unary ('^' power)?  — prawostronnie łączna */
        private fun power(): Double {
            val base = unary()
            skipWs()
            if (!atEnd && s[i] == '^') {
                i++
                return Math.pow(base, power())
            }
            return base
        }

        private fun unary(): Double {
            skipWs()
            if (atEnd) throw IllegalStateException("wzór urywa się przed wartością")
            return when (s[i]) {
                '-' -> { i++; -unary() }
                '+' -> { i++; unary() }
                else -> atom()
            }
        }

        private fun atom(): Double {
            skipWs()
            if (atEnd) throw IllegalStateException("wzór urywa się przed wartością")
            val c = s[i]
            if (c == '(') {
                i++
                val v = expr()
                skipWs()
                if (atEnd || s[i] != ')') throw IllegalStateException("brak nawiasu zamykającego")
                i++
                return v
            }
            if (c.isDigit() || c == '.') return number()
            if (c.isLetter() || c == '_') return name()
            throw IllegalStateException("nieznany znak „$c”")
        }

        private fun number(): Double {
            val start = i
            if (s.startsWith("0x", i, true)) {
                i += 2
                val hs = i
                while (i < s.length && (s[i].isDigit() || s[i] in 'a'..'f' || s[i] in 'A'..'F')) i++
                if (i == hs) throw IllegalStateException("puste 0x")
                return s.substring(hs, i).toLong(16).toDouble()
            }
            while (i < s.length && (s[i].isDigit() || s[i] == '.')) i++
            if (i < s.length && (s[i] == 'e' || s[i] == 'E')) {
                val save = i
                i++
                if (i < s.length && (s[i] == '+' || s[i] == '-')) i++
                if (i < s.length && s[i].isDigit()) {
                    while (i < s.length && s[i].isDigit()) i++
                } else {
                    i = save
                }
            }
            return s.substring(start, i).toDouble()
        }

        private fun name(): Double {
            val start = i
            while (i < s.length && (s[i].isLetterOrDigit() || s[i] == '_')) i++
            val id = s.substring(start, i)
            // Funkcja? (nazwa, po której jest nawias)
            skipWs()
            if (!atEnd && s[i] == '(') {
                i++
                val arg = expr()
                skipWs()
                if (atEnd || s[i] != ')') throw IllegalStateException("brak nawiasu zamykającego po $id")
                i++
                return when (id.lowercase()) {
                    "abs" -> kotlin.math.abs(arg)
                    "sqrt" -> kotlin.math.sqrt(arg)
                    "exp" -> kotlin.math.exp(arg)
                    "ln", "log" -> kotlin.math.ln(arg)
                    "log10" -> kotlin.math.log10(arg)
                    "sin" -> kotlin.math.sin(arg)
                    "cos" -> kotlin.math.cos(arg)
                    "tan" -> kotlin.math.tan(arg)
                    // Nieznana funkcja: lepiej zgłosić, że wzoru nie rozumiemy, niż policzyć coś innego.
                    else -> throw IllegalStateException("nieznana funkcja $id")
                }
            }
            return when {
                id.equals("x", true) -> x
                id.equals("pi", true) -> Math.PI
                id.equals("e", true) -> Math.E
                // `null` w miejscu zmiennej znaczy w XDF-ach „brak", czyli brak przeliczania.
                id.equals("null", true) -> x
                else -> throw IllegalStateException("nieznana zmienna $id")
            }
        }
    }
}
