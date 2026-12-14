package com.jarvis.mobileai.automation

import java.text.DecimalFormat

/**
 * Evaluates math expressions locally AND opens the Calculator app,
 * delegating on-screen button tapping to JarvisAccessibilityService if active.
 */
class CalculatorAutomator(
    private val appLauncher: AppLauncher
) {

    fun openAndCalculate(expression: String): String? {
        val result = evaluateExpression(expression) ?: return null

        // Launch device Calculator app
        appLauncher.openAppByName("Calculator")

        // If Accessibility Service is active, also tap the expression on the Calculator UI
        JarvisAccessibilityService.instance?.queueCalculatorInput(expression)

        val formatter = DecimalFormat("#.####")
        return formatter.format(result)
    }

    internal fun evaluateExpression(expr: String): Double? {
        return try {
            object {
                var pos = -1
                var ch = 0

                fun nextChar() {
                    ch = if (++pos < expr.length) expr[pos].code else -1
                }

                fun eat(charToEat: Int): Boolean {
                    while (ch == ' '.code) nextChar()
                    if (ch == charToEat) {
                        nextChar()
                        return true
                    }
                    return false
                }

                fun parse(): Double {
                    nextChar()
                    val x = parseExpression()
                    if (pos < expr.length) throw RuntimeException("Unexpected: ${ch.toChar()}")
                    return x
                }

                fun parseExpression(): Double {
                    var x = parseTerm()
                    while (true) {
                        x = when {
                            eat('+'.code) -> x + parseTerm()
                            eat('-'.code) -> x - parseTerm()
                            else -> return x
                        }
                    }
                }

                fun parseTerm(): Double {
                    var x = parseFactor()
                    while (true) {
                        x = when {
                            eat('*'.code) -> x * parseFactor()
                            eat('/'.code) -> x / parseFactor()
                            else -> return x
                        }
                    }
                }

                fun parseFactor(): Double {
                    if (eat('+'.code)) return parseFactor()
                    if (eat('-'.code)) return -parseFactor()
                    val startPos = pos
                    return if (eat('('.code)) {
                        val inner = parseExpression()
                        eat(')'.code)
                        inner
                    } else if ((ch in '0'.code..'9'.code) || ch == '.'.code) {
                        while ((ch in '0'.code..'9'.code) || ch == '.'.code) nextChar()
                        expr.substring(startPos, pos).toDouble()
                    } else {
                        throw RuntimeException("Unexpected: ${ch.toChar()}")
                    }
                }
            }.parse()
        } catch (_: Exception) {
            null
        }
    }
}
