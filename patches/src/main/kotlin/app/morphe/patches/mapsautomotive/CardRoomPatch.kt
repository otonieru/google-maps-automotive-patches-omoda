package app.morphe.patches.mapsautomotive

import app.morphe.patcher.extensions.InstructionExtensions.addInstruction
import app.morphe.patcher.patch.bytecodePatch

private const val CARD_ROOM_CLASS = "Lapp/morphe/extension/mapsautomotive/patches/CardRoom;"

/**
 * Fork addition for MyLauncher 3.36's "Music player and Dock over Maps" (Chery Omoda): Maps fills the screen while
 * MyLauncher floats its dock and a music card over it. The extension asks MyLauncher how far they cover the screen
 * from each edge and adds that to the window insets of Maps' screens, so Maps keeps its controls in the free area
 * while the map draws underneath (CardRoom.java). Main process only; without MyLauncher nothing changes.
 */
@Suppress("unused")
val cardRoomPatch = bytecodePatch(
    name = "Room for MyLauncher's music card",
    description = "Keeps Maps' buttons and cards clear of MyLauncher's floating dock and music card when " +
        "\"Music player and Dock over Maps\" is on. Without MyLauncher, or with that setting off, nothing changes.",
    default = true,
) {
    compatibleWith(compatibility)
    dependsOn(automotiveMicroGPatch)

    execute {
        requireExtensionMethod(CARD_ROOM_CLASS, "onApplicationCreate", listOf("Landroid/content/Context;"), "V")
        val method = findHierarchyHook(APPLICATION_CLASS, "Maps application onCreate") {
            it.name == "onCreate" && it.returnType == "V" && it.parameterTypes.isEmpty()
        }
        method.addInstruction(
            0,
            "invoke-static/range { p0 .. p0 }, $CARD_ROOM_CLASS->onApplicationCreate(Landroid/content/Context;)V",
        )
        IncludedFeatures.features += "card_room"
    }
}
