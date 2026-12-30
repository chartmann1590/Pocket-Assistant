package com.charles.pocketassistant.data.lists

import androidx.compose.ui.graphics.Color

/**
 * Round-17: Color palette for task lists.
 * 
 * Deterministic hash of lowercase list name to a fixed palette of 12 colors.
 * This ensures colors are stable across devices, re-imports, and app restarts.
 */
object ListColors {
    
    /**
     * Fixed palette of 12 distinct colors for task lists.
     * Chosen for visual clarity and accessibility.
     */
    val PALETTE: List<Color> = listOf(
        Color(0xFF3B82F6), // Blue
        Color(0xFFEF4444), // Red
        Color(0xFF10B981), // Green
        Color(0xFFF59E0B), // Amber
        Color(0xFF8B5CF6), // Violet
        Color(0xFFEC4899), // Pink
        Color(0xFF14B8A6), // Teal
        Color(0xFFF97316), // Orange
        Color(0xFF6366F1), // Indigo
        Color(0xFF84CC16), // Lime
        Color(0xFF06B6D4), // Cyan
        Color(0xFFA855F7)  // Purple
    )
    
    /**
     * Get a deterministic color for a list name.
     * 
     * Uses a simple hash of the lowercase name to index into the palette.
     * This guarantees the same name always gets the same color.
     * 
     * @param listName The name of the list (case-insensitive)
     * @return A color from the palette
     */
    fun colorForList(listName: String?): Color {
        if (listName.isNullOrBlank()) return PALETTE[0]
        val index = hashName(listName)
        return PALETTE[index]
    }
    
    /**
     * Hash a list name to an index in the palette.
     * 
     * Simple, stable hash function using lowercase characters.
     * 
     * @param name The list name (will be lowercased)
     * @return Index into PALETTE
     */
    private fun hashName(name: String): Int {
        val lower = name.lowercase()
        if (lower.isEmpty()) return 0
        
        // Simple hash: sum of character codes modulo palette size
        var hash = 0
        for (char in lower) {
            hash = (hash * 31 + char.code) and 0x7FFFFFFF
        }
        
        return hash % PALETTE.size
    }
}
