package com.portalmuse.gadget

import java.io.IOException
import java.time.LocalDate
import com.portalmuse.core.ScreenChoice
import com.portalmuse.core.RadioChoice
import com.portalmuse.core.LightsChoice
import com.portalmuse.core.RoutinePlan
import com.portalmuse.core.Countdown
import com.portalmuse.core.TextSize
import com.portalmuse.core.Theme
import com.portalmuse.core.Widget
import com.portalmuse.core.Routine
import com.portalmuse.core.QuickPhrase
import com.portalmuse.core.WakePhrase
import com.portalmuse.core.WakeVerification
import com.portalmuse.core.tr
import kotlin.math.abs
import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.TimePickerDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings as SystemSettings
import android.text.InputType
import android.view.View
import android.webkit.WebView
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import com.portalmuse.core.HomeEntity
import com.portalmuse.core.HomeKind
import com.portalmuse.core.HomeTarget
import com.portalmuse.core.HomeToken
import com.portalmuse.core.HouseCatalog
import com.portalmuse.core.NightSettings
import com.portalmuse.core.PresenceConfig
import com.portalmuse.core.QuietHours
import com.portalmuse.core.SdkToken
import java.text.DateFormat
import java.util.Date
import kotlin.concurrent.thread

private const val WAKE_PERMISSION_REQUEST = 9
/** The SDK's settings and its measurements on synthetic voices. */
private val SENSITIVITIES = listOf(
    tr("low", "basse") to tr("fewer false alarms", "moins de fausses alertes"),
    tr("normal", "normale") to tr("the SDK's setting", "le réglage du SDK"),
    tr("high", "haute") to tr(
        "hears you better, but about three times more false alarms",
        "vous entend mieux, mais environ trois fois plus de fausses alertes",
    ),
)
private data class VerifyChoice(val threshold: Float, val name: String, val detail: String)

private val VERIFY_CHOICES = listOf(
    VerifyChoice(
        WakeVerification.THRESHOLD_STRICT,
        tr("strict", "strict"),
        tr("fewer false wakes", "moins de faux réveils"),
    ),
    VerifyChoice(
        WakeVerification.THRESHOLD_NORMAL,
        tr("normal", "normal"),
        tr("the default", "le réglage par défaut"),
    ),
    VerifyChoice(
        WakeVerification.THRESHOLD_SENSITIVE,
        tr("sensitive", "sensible"),
        tr(
            "hears you better, and may wake by mistake more often",
            "vous entend mieux, et peut se déclencher plus souvent par erreur",
        ),
    ),
)

private const val LOCATION_PERMISSION_REQUEST = 10
private const val CAMERA_PERMISSION_REQUEST = 11
private const val PRESENCE_MIC_REQUEST = 12
private const val PRESENCE_CAMERA_REQUEST = 13

private val TEACH_SCREEN = tr(
    "Remember this: the Portal Muse gadget is a 10 inch touchscreen standing at my home. Its calls are " +
        "announced to you as coming from a wearable, but it has a large screen. When I talk to you from it or " +
        "say “on the Portal”, use its commands rather than my phone: display.show_page and display.show_images " +
        "to show things, display.notify for a banner, display.ask to ask for my approval, apps.save for a " +
        "small app, feed.set for my feed. During a call, when I ask for louder, quieter or a volume level, the " +
        "Portal does it by itself and hangs up: you have nothing to do. Without waiting for me to ask, show on " +
        "the Portal what deserves my attention: home.set_cards for important appointments and reminders (also " +
        "when I ask from my phone or computer), display.open_url to continue a page, alarm.set to wake me, " +
        "radio.play for the radio, lights.set for the lights if you have it. In calls, show the facts you say " +
        "with display.tiles; display.recipe for a recipe, countdown.set for dates and birthdays, routine.run " +
        "when I say good morning, good night or that I am leaving. home.list and home.run are for a Home " +
        "Assistant scene, script or switch on the allow list, if you have them.",
    "Retiens ceci : le gadget Portal Muse est un écran tactile de 10 pouces " +
        "posé chez moi. Ses appels te sont annoncés comme venant d'un accessoire portable, mais il a un grand écran. " +
        "Quand je te parle depuis lui ou que je dis « sur le Portal », utilise ses commandes plutôt que mon " +
        "téléphone : display.show_page et display.show_images pour montrer, display.notify pour une bannière, " +
        "display.ask pour me demander un accord, apps.save pour une petite appli, feed.set pour mon fil. " +
        "Pendant un appel, quand je demande plus fort, moins fort ou un niveau de volume, le Portal le fait " +
        "lui-même puis raccroche : tu n'as rien à faire. Sans attendre que je le demande, affiche sur le Portal " +
        "ce qui mérite mon attention : home.set_cards pour mes rendez-vous importants et rappels (aussi quand " +
        "je te le demande depuis mon téléphone ou mon ordinateur), display.open_url pour poursuivre une page, " +
        "alarm.set pour me réveiller, radio.play pour la radio, lights.set pour les lumières si tu l'as. " +
        "En appel, montre les informations que tu dis avec display.tiles. display.recipe pour une recette, " +
        "countdown.set pour les dates et anniversaires, routine.run quand je dis bonjour la maison, bonne " +
        "nuit ou que je pars. home.list et home.run servent à une scène, un script ou un interrupteur Home " +
        "Assistant de la liste autorisée, si tu les as.",
)

/** The kiosk's maintenance menu. [reload] reloads the dashboard. */
class MaintenanceMenu(
    private val activity: Activity,
    private val settings: Settings,
    private val onWakeWordChanged: () -> Unit,
    private val onQuickPhraseChanged: () -> Unit,
    private val onHomeChanged: (dimNow: Boolean) -> Unit,
    /** Sends a message to Muse in the user's name and shows its reply. */
    private val tell: (String) -> Unit,
    private val reload: () -> Unit,
    private val onDiagnostics: () -> Unit,
    private val onBrightnessChanged: () -> Unit,
) {
    private val secrets = SecretStore(activity)
    private var pendingPresence: PresenceChoice? = null

    private enum class PresenceChoice { SOUND, CAMERA, FACE }

    /** The Portal forces a white dialog background: a light theme is needed to read the text. */
    private fun dialog() = AlertDialog.Builder(activity, android.R.style.Theme_Material_Light_Dialog_Alert)

    private class Entry(val label: String, val run: () -> Unit)

    private fun yes(value: Boolean) = if (value) tr("yes", "oui") else tr("no", "non")

    /** Each setting shows its state, and a touch changes it. */
    fun show(): Unit = list(
        "Maintenance",
        listOf(
            Entry(tr("Voice and calls", "Voix et appels"), ::voiceMenu),
            Entry(tr("What Muse may do", "Ce que Muse peut faire"), ::rightsMenu),
            Entry(tr("Screen", "Écran"), ::screenMenu),
            Entry(tr("Philips Hue lights", "Lumières Philips Hue"), ::lightsMenu),
            Entry("Home Assistant", ::homeMenu),
            Entry("Routines", ::routinesMenu),
            Entry(tr("Muse connection", "Connexion à Muse"), ::connectionMenu),
            Entry(tr("Diagnostics", "Diagnostic"), onDiagnostics),
            Entry(tr(
                "Show diagnostics when an error happens: ${yes(settings.diagnosticsOnError)}",
                "Afficher le diagnostic en cas d'erreur : ${yes(settings.diagnosticsOnError)}",
            )) {
                settings.diagnosticsOnError = !settings.diagnosticsOnError
                show()
            },
            Entry(tr("Update the app", "Mettre à jour l'application"), ::checkUpdate),
            Entry(tr("Information", "Informations"), ::showInfo),
            Entry(tr("Leave the kiosk", "Quitter le kiosque")) { activity.finishAndRemoveTask() },
        ),
        back = false,
    )

    private fun list(title: String, entries: List<Entry>, back: Boolean = true) {
        val shown = dialog()
            .setTitle(title)
            .setItems(entries.map { it.label }.toTypedArray()) { _, which -> entries[which].run() }
            .setNegativeButton(tr("Close", "Fermer"), null)
        if (back) shown.setNeutralButton(tr("Back", "Retour")) { _, _ -> show() }
        shown.show()
    }

    private fun voiceMenu(): Unit = list(
        tr("Voice and calls", "Voix et appels"),
        buildList {
            add(
                Entry(tr(
                    "“${settings.wakeName}”: ${if (settings.wakeWord) "on" else "off"}",
                    "« ${settings.wakeName} » : ${if (settings.wakeWord) "activé" else "désactivé"}",
                )) {
                    if (settings.wakeWord) setWakeWord(false) else enableWakeWord()
                },
            )
            if (settings.wakeWord && PhraseWake.available(activity)) {
                add(Entry(tr("Wake words: ${settings.wakeName}", "Mot de réveil : ${settings.wakeName}"), ::chooseWake))
            }
            if (settings.wakeWord && settings.wakePhrase != null && PhraseWake.available(activity)) {
                add(Entry(tr(
                    "Trained check: ${if (settings.wakeVerify) "on" else "off"}",
                    "Vérification entraînée : ${if (settings.wakeVerify) "activée" else "désactivée"}",
                ), ::toggleWakeVerify))
                if (settings.wakeVerify) {
                    val choice = verifyChoice()
                    add(Entry(tr(
                        "Trained-check threshold: ${choice.name}",
                        "Seuil de la vérification : ${choice.name}",
                    ), ::chooseVerifyThreshold))
                }
            }
            // The sensitivity setting belongs to the "Hey Muse" detector.
            if (settings.wakeWord && settings.wakePhrase == null) {
                add(Entry(tr(
                    "Sensitivity: ${SENSITIVITIES[settings.wakeSensitivity].first}",
                    "Sensibilité : ${SENSITIVITIES[settings.wakeSensitivity].first}",
                ), ::chooseSensitivity))
            }
            add(Entry(tr("Quiet hours: ${quietSummary()}", "Heures calmes : ${quietSummary()}"), ::quietMenu))
            add(
                Entry(tr(
                    "Calls: ${if (settings.videoCalls) "with Muse's video" else "voice only"}",
                    "Appels : ${if (settings.videoCalls) "avec la vidéo de Muse" else "voix seule"}",
                )) {
                    settings.videoCalls = !settings.videoCalls
                    voiceMenu()
                },
            )
            add(
                Entry(tr(
                    "Sounds in video calls: ${yes(settings.callSounds)}",
                    "Sons en appel vidéo : ${yes(settings.callSounds)}",
                )) {
                    settings.callSounds = !settings.callSounds
                    voiceMenu()
                },
            )
            if (settings.screenAllowed) add(
                Entry(tr(
                    "Tiles after each answer in a call: ${yes(settings.callTiles)}",
                    "Tuiles après chaque réponse en appel : ${yes(settings.callTiles)}",
                )) {
                    settings.callTiles = !settings.callTiles
                    voiceMenu()
                },
            )
            add(
                Entry(tr(
                    "If the wake call does not go through, send a voice note: ${yes(settings.voiceNoteFallback)}",
                    "Si l'appel du mot de réveil n'aboutit pas, envoyer une note vocale : ${yes(settings.voiceNoteFallback)}",
                )) {
                    settings.voiceNoteFallback = !settings.voiceNoteFallback
                    voiceMenu()
                },
            )
            add(
                Entry(tr(
                    "Replies read aloud: ${yes(settings.spokenReplies)}",
                    "Réponses lues à voix haute : ${yes(settings.spokenReplies)}",
                )) {
                    settings.spokenReplies = !settings.spokenReplies
                    voiceMenu()
                },
            )
            add(
                Entry(tr(
                    "“Stop” while a sound plays: ${if (settings.quickPhrases) "on" else "off"}",
                    "« Stop » pendant un son : ${if (settings.quickPhrases) "activé" else "désactivé"}",
                )) {
                    if (settings.quickPhrases) {
                        settings.quickPhrases = false
                        onQuickPhraseChanged()
                        voiceMenu()
                    } else {
                        enableQuickPhrases()
                    }
                },
            )
            if (settings.quickPhrases) add(
                Entry(tr(
                    "Alarm snooze: ${settings.snoozeMinutes} minutes",
                    "Répétition de l'alarme : ${settings.snoozeMinutes} minutes",
                ), ::chooseSnooze),
            )
            add(
                Entry(tr(
                    "Separate conversation for written messages: ${yes(settings.separateChat)}",
                    "Conversation à part pour les messages écrits : ${yes(settings.separateChat)}",
                )) {
                    settings.separateChat = !settings.separateChat
                    voiceMenu()
                },
            )
        },
    )

    private fun rightsMenu(): Unit = list(
        tr("What Muse may do", "Ce que Muse peut faire"),
        buildList {
            add(Entry(tr(
                "Use the screen: ${yes(settings.screenAllowed)}",
                "Utiliser l'écran : ${yes(settings.screenAllowed)}",
            )) { allowScreen(!settings.screenAllowed) })
            if (settings.screenAllowed) add(Entry(tr(
                "Teach Muse to use this screen",
                "Apprendre à Muse à utiliser cet écran",
            ), ::teachScreen))
            add(
                Entry(tr(
                    "“Look at this” photos: ${yes(settings.cameraAllowed)}",
                    "Photos « Regarde ça » : ${yes(settings.cameraAllowed)}",
                )) {
                    if (settings.cameraAllowed) allowCamera(false) else enableCamera()
                },
            )
            if (settings.cameraAllowed) {
                add(
                    Entry(tr(
                        "Keep sent photos in Muse's files: ${yes(settings.keepPhotos)}",
                        "Ranger les photos envoyées chez Muse : ${yes(settings.keepPhotos)}",
                    )) {
                        settings.keepPhotos = !settings.keepPhotos
                        rightsMenu()
                    },
                )
            }
            add(
                Entry(tr(
                    "Bluetooth: ${yes(settings.bluetoothAllowed)}",
                    "Bluetooth : ${yes(settings.bluetoothAllowed)}",
                )) {
                    if (settings.bluetoothAllowed) allowBluetooth(false) else enableBluetooth()
                },
            )
            add(
                Entry(tr(
                    "Home: ${yes(settings.homeForMuse)}",
                    "Maison : ${yes(settings.homeForMuse)}",
                )) {
                    if (settings.homeForMuse) allowHome(false) else enableHome()
                },
            )
            val known = settings.bluetoothDevices.size
            if (known > 0) add(Entry(tr(
                "Forget the allowed Bluetooth devices ($known)",
                "Oublier les objets Bluetooth autorisés ($known)",
            ), ::forgetBluetooth))
            add(
                Entry(tr(
                    "Be told about crashes: ${yes(settings.crashReports)}",
                    "Être prévenu des pannes : ${yes(settings.crashReports)}",
                )) {
                    settings.crashReports = !settings.crashReports
                    rightsMenu()
                },
            )
        },
    )

    private fun screenMenu(): Unit = list(
        tr("Screen", "Écran"),
        buildList {
            add(Entry(tr("Night mode: ${nightSummary()}", "Mode nuit : ${nightSummary()}"), ::nightMenu))
            if (RoomLight.present(activity)) {
                add(Entry(tr(
                    "Brightness: ${brightnessSummary()}",
                    "Luminosité : ${brightnessSummary()}",
                ), ::brightnessMenu))
            }
            add(Entry(tr("Presence", "Présence"), ::presenceMenu))
            add(Entry(tr("Theme: ${settings.theme.label}", "Thème : ${settings.theme.label}")) {
                choose(tr("Theme", "Thème"), Theme.entries.map { it.label }, settings.theme.ordinal) {
                    settings.theme = Theme.entries[it]
                }
            })
            add(Entry(tr("Text size: ${settings.textSize.label}", "Taille du texte : ${settings.textSize.label}")) {
                choose(tr("Text size", "Taille du texte"), TextSize.entries.map { it.label }, settings.textSize.ordinal) {
                    settings.textSize = TextSize.entries[it]
                }
            })
            add(Entry(tr("Home page widgets", "Widgets de l'accueil"), ::chooseWidgets))
            add(Entry(tr("Dates to count down to", "Comptes à rebours et anniversaires"), ::countdownMenu))
            if (HueCenter.paired(activity)) {
                add(Entry(tr("Light buttons on the home page", "Boutons de lumières sur l'accueil"), ::chooseHomeRooms))
            }
            add(
                Entry(tr(
                    "Latest messages under “More”: ${yes(settings.historyShown)}",
                    "Derniers messages sous « Plus » : ${yes(settings.historyShown)}",
                )) {
                    settings.historyShown = !settings.historyShown
                    onHomeChanged(false)
                    screenMenu()
                },
            )
            if (settings.screenAllowed) {
                add(
                    Entry(tr(
                        "Automatic updates from Muse: ${yes(settings.proactive)}",
                        "Mises à jour automatiques de Muse : ${yes(settings.proactive)}",
                    )) {
                        settings.proactive = !settings.proactive
                        screenMenu()
                    },
                )
                add(Entry(tr("Update the screen now", "Mettre l'écran à jour maintenant")) {
                    val sent = Proactive.check(activity, now = true)
                    toast(
                        if (sent) tr("Asked. The cards arrive in a few minutes.", "Demandé. Les cartes arrivent dans quelques minutes.")
                        else tr("Muse is unreachable or already working on it.", "Muse est injoignable ou s'en occupe déjà."),
                    )
                })
            }
            if (FrameStore.load(activity) != null) add(Entry(tr(
                "Remove the frame photos",
                "Retirer les photos du cadre",
            ), ::removeFrame))
            add(Entry(tr("Dashboard address", "Adresse du tableau de bord"), ::editUrl))
            add(Entry(tr("Reload the page", "Recharger la page"), reload))
            if (!SystemSettings.canDrawOverlays(activity)) {
                add(Entry(tr("Allow the screen at startup", "Autoriser l'écran au démarrage"), ::allowBootScreen))
            }
        },
    )

    private fun chooseWidgets() {
        val widgets = Widget.entries
        val hidden = settings.hiddenWidgets
        checklist(
            tr("Home page widgets", "Widgets de l'accueil"), widgets.map { it.label },
            BooleanArray(widgets.size) { widgets[it].id !in hidden },
        ) { ticked ->
            settings.hiddenWidgets = widgets.filterIndexed { index, _ -> !ticked[index] }.map { it.id }.toSet()
            onHomeChanged(false)
        }
    }

    /** One choice among a few; the screen is then built again to take it. */
    private fun choose(title: String, names: List<String>, current: Int, set: (Int) -> Unit) {
        dialog()
            .setTitle(title)
            .setSingleChoiceItems(names.toTypedArray(), current) { shown, which ->
                set(which)
                shown.dismiss()
                activity.recreate()
            }
            .setNegativeButton(tr("Cancel", "Annuler"), null)
            .show()
    }

    private fun countdownMenu() {
        val today = LocalDate.now()
        val all = CountdownStore.load(activity).sortedBy { it.daysLeft(today) }
        list(
            tr("Counted dates", "Comptes à rebours"),
            listOf(Entry(tr("Add a date…", "Ajouter une date…"), ::addCountdown)) + all.map { countdown ->
                val left = countdown.daysLeft(today)
                val wait = if (left < 0) tr("past", "passée") else Countdown.label(left)
                Entry("${countdown.name}  ·  ${countdown.date}  ·  $wait") {
                    confirm(
                        tr("Remove this date?", "Retirer cette date ?"), countdown.name, tr("Remove", "Retirer"),
                    ) {
                        CountdownStore.remove(activity, countdown.name)
                        onHomeChanged(false)
                    }
                }
            },
        )
    }

    private fun addCountdown() {
        val builder = dialog()
        val name = EditText(builder.context).apply {
            hint = tr("Name, for example Holidays", "Nom, par exemple Vacances")
            setSingleLine()
        }
        val date = EditText(builder.context).apply {
            hint = tr("DD/MM/YYYY, or DD/MM every year", "JJ/MM/AAAA, ou JJ/MM chaque année")
            inputType = InputType.TYPE_CLASS_DATETIME
            setSingleLine()
        }
        val fields = LinearLayout(builder.context).apply {
            orientation = LinearLayout.VERTICAL
            addView(name)
            addView(date)
        }
        builder
            .setTitle(tr("A date to count down to", "Une date à attendre"))
            .setView(fields)
            .setPositiveButton(tr("Add", "Ajouter")) { _, _ ->
                val added = Countdown.of(name.text.toString(), date.text.toString())
                when {
                    added == null -> toast(tr("Give a name and a date such as 25/12.", "Donnez un nom et une date comme 25/12."))
                    !CountdownStore.set(activity, added) -> toast(tr("Too many dates.", "Trop de dates."))
                    else -> onHomeChanged(false)
                }
            }
            .setNegativeButton(tr("Cancel", "Annuler"), null)
            .show()
    }

    private fun chooseHomeRooms() {
        thread(name = "home-rooms") {
            val names = try {
                HueCenter.rooms(activity.applicationContext).map { it.name }
            } catch (e: IOException) {
                null
            }
            activity.runOnUiThread {
                if (names == null) return@runOnUiThread toast(HueCenter.unreachable())
                val chosen = settings.homeRooms
                checklist(
                    tr("Light buttons", "Boutons de lumières"), names,
                    BooleanArray(names.size) { names[it] in chosen },
                ) { ticked ->
                    settings.homeRooms = names.filterIndexed { index, _ -> ticked[index] }.toSet()
                    onHomeChanged(false)
                }
            }
        }
    }

    private fun checklist(title: String, names: List<String>, ticked: BooleanArray, done: (BooleanArray) -> Unit) {
        dialog()
            .setTitle(title)
            .setMultiChoiceItems(names.toTypedArray(), ticked) { _, which, on -> ticked[which] = on }
            .setPositiveButton("OK") { _, _ -> done(ticked) }
            .setNegativeButton(tr("Cancel", "Annuler"), null)
            .show()
    }

    private fun routinesMenu(): Unit = list(
        "Routines",
        Routine.entries.map { routine -> Entry(routine.label) { routineMenu(routine) } },
    )

    /** One routine: a touch moves a setting to its next value. */
    private fun routineMenu(routine: Routine, fetch: Boolean = true) {
        val plan = Routines.plan(activity, routine)
        // The saved scene is an id. Read its name once, and do not write the id to the log.
        if (fetch && plan.homeScene != null && HouseCenter.label(plan.homeScene) == null && HouseCenter.ready(activity)) {
            thread(name = "home-names") {
                HouseCenter.lookup(activity)
                activity.runOnUiThread { if (!activity.isFinishing) routineMenu(routine, fetch = false) }
            }
            return
        }
        fun change(next: RoutinePlan) {
            Routines.save(activity, routine, next)
            routineMenu(routine, fetch = false)
        }
        val lights = when (plan.lights) {
            LightsChoice.ON -> tr("switch on", "allumer")
            LightsChoice.OFF -> tr("switch off", "éteindre")
            LightsChoice.KEEP -> tr("leave as they are", "ne pas toucher")
        }
        val radio = when (plan.radio) {
            RadioChoice.PLAY -> tr("play", "lancer")
            RadioChoice.STOP -> tr("stop", "arrêter")
            RadioChoice.KEEP -> tr("leave as it is", "ne pas toucher")
        }
        val screen = when (plan.screen) {
            ScreenChoice.DAY -> tr("light up", "allumer")
            ScreenChoice.NIGHT -> tr("night mode", "mode nuit")
            ScreenChoice.KEEP -> tr("leave as it is", "ne pas toucher")
        }
        fun <T : Enum<T>> after(value: T, all: List<T>) = all[(value.ordinal + 1) % all.size]
        list(
            routine.label,
            listOf(
                Entry(tr("Lights: $lights", "Lumières : $lights")) {
                    change(plan.copy(lights = after(plan.lights, LightsChoice.entries)))
                },
                Entry(tr("Radio: $radio", "Radio : $radio")) {
                    change(plan.copy(radio = after(plan.radio, RadioChoice.entries)))
                },
                Entry(tr("Screen: $screen", "Écran : $screen")) {
                    change(plan.copy(screen = after(plan.screen, ScreenChoice.entries)))
                },
                Entry(tr("Tiles from Muse: ${yes(plan.brief)}", "Tuiles de Muse : ${yes(plan.brief)}")) {
                    change(plan.copy(brief = !plan.brief))
                },
                Entry(tr("Home scene: ${sceneLabel(plan)}", "Scène maison : ${sceneLabel(plan)}")) {
                    chooseRoutineScene(routine, plan)
                },
                Entry(tr("Try it now", "Essayer maintenant")) { Routines.run(activity, routine) },
            ),
        )
    }

    private fun checkUpdate() {
        toast(tr("Looking for a new version…", "Recherche d'une nouvelle version…"))
        Updater.check(activity) { release, message ->
            if (activity.isFinishing) return@check
            if (release == null) {
                toast(message)
                return@check
            }
            confirm(
                tr("Update the app?", "Mettre à jour l'application ?"),
                message + tr(
                    "\n\nIt comes from the project's releases on GitHub. The Portal then asks you to confirm.",
                    "\n\nElle vient des versions publiées du projet sur GitHub. Le Portal vous demande ensuite de confirmer.",
                ),
                tr("Update", "Mettre à jour"),
            ) {
                if (Updater.allowed(activity)) {
                    Updater.install(activity, release)
                } else {
                    toast(tr(
                        "Allow Portal Muse to install, come back, then ask for the update again.",
                        "Autorisez Portal Muse à installer, revenez, puis redemandez la mise à jour.",
                    ))
                }
            }
        }
    }

    private fun lightsMenu(): Unit = list(
        tr("Philips Hue lights", "Lumières Philips Hue"),
        buildList {
            if (HueCenter.paired(activity)) {
                add(Entry(tr(
                    "Muse may switch the lights: ${yes(settings.lightsForMuse)}",
                    "Muse peut commander les lumières : ${yes(settings.lightsForMuse)}",
                )) {
                    settings.lightsForMuse = !settings.lightsForMuse
                    service(GadgetService.ACTION_PAIRING_CHANGED)
                    lightsMenu()
                })
                add(Entry(tr("Forget the Hue bridge", "Oublier le pont Hue"), ::forgetBridge))
            } else {
                add(Entry(tr("Pair the Hue bridge", "Associer le pont Hue"), ::pairBridge))
            }
        },
    )

    private fun pairBridge() = confirm(
        tr("Pair the Hue bridge?", "Associer le pont Hue ?"),
        tr(
            "Touch “Pair”, then press the round button on the bridge within 45 seconds.\n\nThe lights can then " +
                "be driven from this screen, by voice, and by Muse, which sees the names of your rooms. You can " +
                "refuse Muse in this menu.",
            "Touchez « Associer », puis appuyez dans les 45 secondes sur le bouton rond du pont.\n\nLes lumières " +
                "se commandent alors sur cet écran, à la voix et par Muse, qui voit le nom de vos pièces. Vous " +
                "pouvez le refuser à Muse dans ce menu.",
        ),
        tr("Pair", "Associer"),
    ) {
        toast(tr("Now press the button on the bridge.", "Appuyez maintenant sur le bouton du pont."))
        HueCenter.pair(activity) { ok, message ->
            toast(message)
            // The session reopens to declare the lights commands.
            if (ok) service(GadgetService.ACTION_PAIRING_CHANGED)
        }
    }

    private fun forgetBridge() = confirm(
        tr("Forget the Hue bridge?", "Oublier le pont Hue ?"),
        tr(
            "The Portal erases its key. You can also remove it in the Hue app.",
            "Le Portal efface sa clé. Vous pouvez aussi la retirer dans l'application Hue.",
        ),
        tr("Forget", "Oublier"),
    ) {
        HueCenter.forget(activity)
        service(GadgetService.ACTION_PAIRING_CHANGED)
    }

    private fun homeMenu(): Unit = list(
        "Home Assistant",
        buildList {
            val target = HouseCenter.target(activity)
            val address = target?.toString() ?: tr("not set", "non définie")
            add(Entry(tr("Address: $address", "Adresse : $address"), ::editHomeAddress))
            add(Entry(tr(
                "Token: ${HouseCenter.fingerprint(activity)}",
                "Jeton : ${HouseCenter.fingerprint(activity)}",
            ), ::editHomeToken))
            if (HouseCenter.ready(activity)) {
                add(Entry(tr(
                    "Allow scenes, scripts and switches (${settings.homeAllowed.size})",
                    "Autoriser scènes, scripts et interrupteurs (${settings.homeAllowed.size})",
                ), ::chooseAllowed))
                add(Entry(tr(
                    "Scene buttons on the home page (${settings.homeButtons.size})",
                    "Boutons de scènes sur l'accueil (${settings.homeButtons.size})",
                ), ::chooseSceneButtons))
            }
            if (target != null || HouseCenter.hasToken(activity)) {
                add(Entry(tr("Forget Home Assistant", "Oublier Home Assistant"), ::forgetHome))
            }
        },
    )

    private fun editHomeAddress() {
        val builder = dialog()
        val input = EditText(builder.context).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            hint = "192.168.1.20:8123"
            setText(HouseCenter.target(activity)?.toString().orEmpty())
            setSingleLine()
        }
        builder
            .setTitle(tr("Home Assistant address", "Adresse de Home Assistant"))
            .setMessage(tr(
                "A private IP address only, for example 192.168.1.20:8123. Start with https:// if it uses that.",
                "Une adresse IP privée seulement, par exemple 192.168.1.20:8123. Commencez par https:// s'il l'utilise.",
            ))
            .setView(input)
            .setPositiveButton(tr("Save", "Enregistrer")) { _, _ ->
                val target = HomeTarget.parse(input.text.toString())
                if (target == null) {
                    toast(tr(
                        "Give a home network address, such as 192.168.1.20:8123.",
                        "Indiquez une adresse du réseau local, par exemple 192.168.1.20:8123.",
                    ))
                } else if (HouseCenter.saveTarget(activity, target)) {
                    toast(tr("Address saved.", "Adresse enregistrée."))
                    homeMenu()
                } else {
                    toast(tr("Encrypted storage failed.", "Échec du stockage chiffré."))
                }
            }
            .setNegativeButton(tr("Cancel", "Annuler"), null)
            .show()
    }

    /** The token is masked, never shown again or logged. */
    private fun editHomeToken() {
        if (HouseCenter.target(activity) == null) {
            toast(tr("Set the address first.", "Indiquez d'abord l'adresse."))
            return
        }
        val builder = dialog()
        val input = EditText(builder.context).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            hint = tr("Long-lived access token", "Jeton d'accès longue durée")
            setSingleLine()
        }
        builder
            .setTitle(tr("Home Assistant token", "Jeton Home Assistant"))
            .setMessage(tr(
                "A long-lived token from Home Assistant. It is encrypted on this device and never shown again.\n" +
                    "Current token: ${HouseCenter.fingerprint(activity)}.",
                "Un jeton longue durée de Home Assistant. Il est chiffré sur cet appareil et n'est plus affiché.\n" +
                    "Jeton actuel : ${HouseCenter.fingerprint(activity)}.",
            ))
            .setView(input)
            .setPositiveButton(tr("Save", "Enregistrer")) { _, _ ->
                val token = input.text.toString().trim()
                if (!HomeToken.isValid(token)) {
                    toast(tr(
                        "Token not saved: unexpected format (${token.length} characters).",
                        "Jeton non enregistré : format inattendu (${token.length} caractères).",
                    ))
                    return@setPositiveButton
                }
                val wasReady = HouseCenter.ready(activity)
                if (!HouseCenter.saveToken(activity, token)) {
                    toast(tr("Encrypted storage failed.", "Échec du stockage chiffré."))
                    return@setPositiveButton
                }
                toast(tr("Token saved.", "Jeton enregistré."))
                if (settings.homeForMuse && wasReady != HouseCenter.ready(activity)) {
                    service(GadgetService.ACTION_PAIRING_CHANGED)
                }
                homeMenu()
            }
            .setNegativeButton(tr("Cancel", "Annuler"), null)
            .apply {
                if (HouseCenter.hasToken(activity)) {
                    setNeutralButton(tr("Erase", "Effacer")) { _, _ ->
                        val wasReady = HouseCenter.ready(activity)
                        HouseCenter.clearToken(activity)
                        if (settings.homeForMuse && wasReady) service(GadgetService.ACTION_PAIRING_CHANGED)
                        toast(tr("Token erased.", "Jeton effacé."))
                    }
                }
            }
            .show()
    }

    private fun chooseAllowed() = withHouse { catalog ->
        val entities = catalog.entities
        if (entities.isEmpty()) {
            toast(tr("Nothing to allow yet.", "Rien à autoriser pour l'instant."))
            return@withHouse
        }
        val chosen = settings.homeAllowed
        checklist(
            tr("What Muse may run", "Ce que Muse peut lancer"),
            entities.map(::houseLabel),
            BooleanArray(entities.size) { entities[it].id in chosen },
        ) { ticked ->
            settings.homeAllowed = entities.filterIndexed { index, _ -> ticked[index] }.map { it.id }.toSet()
            for (routine in Routine.entries) {
                val plan = Routines.plan(activity, routine)
                val scene = plan.homeScene
                if (scene != null && scene !in settings.homeAllowed) {
                    Routines.save(activity, routine, plan.copy(homeScene = null))
                }
            }
            onHomeChanged(false)
        }
    }

    private fun chooseSceneButtons() = withHouse { catalog ->
        val scenes = catalog.entities.filter { it.kind == HomeKind.SCENE && it.id in settings.homeAllowed }
        if (scenes.isEmpty()) {
            toast(tr("Allow a scene first.", "Autorisez d'abord une scène."))
            return@withHouse
        }
        val chosen = settings.homeButtons
        checklist(
            tr("Scene buttons", "Boutons de scènes"),
            scenes.map { it.name },
            BooleanArray(scenes.size) { scenes[it].id in chosen },
        ) { ticked ->
            settings.homeButtons = scenes.filterIndexed { index, _ -> ticked[index] }.map { it.id }.toSet()
            onHomeChanged(false)
        }
    }

    private fun chooseRoutineScene(routine: Routine, plan: RoutinePlan) {
        if (!HouseCenter.ready(activity)) {
            toast(tr(
                "Set the Home Assistant address and token first.",
                "Indiquez d'abord l'adresse et le jeton Home Assistant.",
            ))
            return
        }
        withHouse { catalog ->
            val scenes = catalog.entities.filter { it.kind == HomeKind.SCENE && it.id in settings.homeAllowed }
            if (scenes.isEmpty()) {
                toast(tr("Allow a scene first.", "Autorisez d'abord une scène."))
                return@withHouse
            }
            val names = arrayOf(tr("None", "Aucune"), *scenes.map { it.name }.toTypedArray())
            val selected = scenes.indexOfFirst { it.id == plan.homeScene }.let { if (it < 0) 0 else it + 1 }
            dialog()
                .setTitle(tr("Home scene", "Scène maison"))
                .setSingleChoiceItems(names, selected) { shown, which ->
                    Routines.save(activity, routine, plan.copy(homeScene = scenes.getOrNull(which - 1)?.id))
                    shown.dismiss()
                    routineMenu(routine, fetch = false)
                }
                .setNegativeButton(tr("Cancel", "Annuler"), null)
                .show()
        }
    }

    private fun sceneLabel(plan: RoutinePlan): String {
        val id = plan.homeScene ?: return tr("none", "aucune")
        return HouseCenter.label(id) ?: tr("chosen", "choisie")
    }

    private fun houseLabel(entity: HomeEntity): String {
        val kind = when (entity.kind) {
            HomeKind.SCENE -> tr("Scene", "Scène")
            HomeKind.SCRIPT -> "Script"
            HomeKind.SWITCH -> tr("Switch", "Interrupteur")
        }
        return "$kind · ${entity.name}"
    }

    private fun withHouse(done: (HouseCatalog) -> Unit) {
        toast(tr("Asking Home Assistant…", "Interrogation de Home Assistant…"))
        thread(name = "home-catalog") {
            val outcome = HouseCenter.lookup(activity)
            activity.runOnUiThread {
                if (activity.isFinishing) return@runOnUiThread
                when (outcome) {
                    is HouseLookup.Found -> {
                        if (outcome.catalog.truncated) {
                            toast(tr(
                                "Only 40 of each kind are shown.",
                                "Seuls 40 de chaque sorte sont affichés.",
                            ))
                        }
                        done(outcome.catalog)
                    }
                    HouseLookup.Refused -> toast(HouseCenter.refused())
                    HouseLookup.Unreachable -> toast(HouseCenter.unreachable())
                }
            }
        }
    }

    private fun forgetHome() = confirm(
        tr("Forget Home Assistant?", "Oublier Home Assistant ?"),
        tr(
            "The address, the token and the allow list are erased from this device.",
            "L'adresse, le jeton et la liste autorisée sont effacés de cet appareil.",
        ),
        tr("Forget", "Oublier"),
    ) {
        val drop = settings.homeForMuse && HouseCenter.ready(activity)
        HouseCenter.forget(activity)
        onHomeChanged(false)
        if (drop) service(GadgetService.ACTION_PAIRING_CHANGED)
    }

    private fun enableHome() = confirm(
        tr("Allow Muse to use the home?", "Autoriser Muse à utiliser la maison ?"),
        tr(
            "Muse will be able to see and run only the scenes, scripts and switches you allow under Home " +
                "Assistant. The rest of the house stays hidden. You can turn this off here.",
            "Muse pourra voir et lancer seulement les scènes, scripts et interrupteurs que vous autorisez " +
                "dans Home Assistant. Le reste de la maison lui reste invisible. Vous pouvez le refuser ici.",
        ),
        tr("Allow", "Autoriser"),
    ) { allowHome(true) }

    /** The session reopens so Muse gains, or loses, home.list and home.run. */
    private fun allowHome(allowed: Boolean) {
        settings.homeForMuse = allowed
        service(GadgetService.ACTION_PAIRING_CHANGED)
        toast(if (allowed) {
            tr("Muse may use the home.", "Muse peut utiliser la maison.")
        } else {
            tr("Muse may no longer use the home.", "Muse ne peut plus utiliser la maison.")
        })
    }

    private fun connectionMenu(): Unit = list(
        tr("Muse connection", "Connexion à Muse"),
        buildList {
            if (PairingStatus.open) {
                add(Entry(tr(
                    "Stop pairing",
                    "Arrêter l'appairage",
                )) { service(GadgetService.ACTION_STOP_PAIRING) })
            } else {
                add(Entry(tr("Open Bluetooth pairing", "Ouvrir l'appairage Bluetooth"), ::openPairing))
            }
            add(Entry(tr("Muse SDK token", "Jeton SDK Muse"), ::editToken))
            if (secrets.pairing != null) add(Entry(tr("Unpair from Muse", "Dissocier de Muse"), ::unpair))
        },
    )

    private fun service(action: String) {
        activity.startForegroundService(Intent(activity, GadgetService::class.java).setAction(action))
    }

    private fun toast(text: String) = Toast.makeText(activity, text, Toast.LENGTH_LONG).show()

    private fun openPairing() {
        if (secrets.sdkToken == null) {
            toast(tr("Enter the Muse SDK token first.", "Saisir d'abord le jeton SDK Muse."))
            editToken()
        } else if (secrets.pairing != null) {
            confirm(tr("Pair again?", "Réappairer ?"), tr(
                "The Portal is already paired. Pairing again replaces the tokens.",
                "Le Portal est déjà appairé. Un nouvel appairage remplace les jetons.",
            ), tr("Pair again", "Réappairer")) {
                service(GadgetService.ACTION_START_PAIRING)
            }
        } else {
            service(GadgetService.ACTION_START_PAIRING)
        }
    }

    private fun confirm(title: String, message: String, action: String, run: () -> Unit) {
        dialog().setTitle(title).setMessage(message)
            .setPositiveButton(action) { _, _ -> run() }
            .setNegativeButton(tr("Cancel", "Annuler"), null)
            .show()
    }

    private fun unpair() = confirm(
        tr("Unpair from Muse?", "Dissocier de Muse ?"),
        tr(
            "The tokens are erased from the Portal. Also remove the device in the Muse app.",
            "Les jetons sont effacés du Portal. Retirez aussi l'appareil dans l'app Muse.",
        ),
        tr("Unpair", "Dissocier"),
    ) {
        secrets.deletePairing()
        AvatarStore.clear(activity)
        FrameStore.clear(activity)
        AppStore.clear(activity)
        FeedStore.clear(activity)
        CardStore.clear(activity)
        Recipes.clear(activity)
        CountdownStore.clear(activity)
        settings.forgetChatSession()
        BleCentral.closeAll()
        settings.forgetBluetoothDevices()
        settings.customShortcuts = emptyList()
        onHomeChanged(false)
        service(GadgetService.ACTION_PAIRING_CHANGED)
        toast(tr("Tokens erased from the Portal.", "Jetons effacés du Portal."))
    }

    private fun teachScreen() = confirm(
        tr("Teach Muse about this screen?", "Apprendre l'écran à Muse ?"),
        tr(
            "This message goes into your conversation, so that Muse remembers it:\n\n“$TEACH_SCREEN”",
            "Ce message part dans votre conversation, pour que Muse s'en souvienne :\n\n« $TEACH_SCREEN »",
        ),
        tr("Send", "Envoyer"),
    ) { tell(TEACH_SCREEN) }

    /** The session reopens to declare, or remove, the screen commands. */
    private fun allowScreen(allowed: Boolean) {
        settings.screenAllowed = allowed
        service(GadgetService.ACTION_PAIRING_CHANGED)
        onHomeChanged(false)
        toast(if (allowed) tr("Muse may use the screen.", "Muse peut utiliser l'écran.") else tr(
            "Muse may no longer use the screen.",
            "Muse ne peut plus utiliser l'écran.",
        ))
    }

    private fun brightnessSummary(): String {
        val light = settings.roomLight
        val mode = if (light.automatic) tr("automatic", "automatique") else tr("manual", "manuel")
        return if (light.automatic) "$mode, ${offsetLabel(light.offset)}" else mode
    }

    private fun offsetLabel(offset: Int) = when (offset.coerceIn(-3, 3)) {
        -3 -> tr("much darker", "beaucoup plus sombre")
        -2 -> tr("darker", "plus sombre")
        -1 -> tr("a little darker", "un peu plus sombre")
        1 -> tr("a little brighter", "un peu plus clair")
        2 -> tr("brighter", "plus clair")
        3 -> tr("much brighter", "beaucoup plus clair")
        else -> tr("as measured", "comme mesuré")
    }

    private fun brightnessMenu() {
        val light = settings.roomLight
        val entries = buildList {
            add((if (light.automatic) tr("Automatic: yes", "Automatique : oui") else tr(
                "Automatic: no",
                "Automatique : non",
            )) to {
                settings.roomLight = light.copy(automatic = !light.automatic)
                onBrightnessChanged()
                brightnessMenu()
            })
            if (light.automatic) {
                add(tr(
                    "Shift: ${offsetLabel(light.offset)}",
                    "Décalage : ${offsetLabel(light.offset)}",
                ) to ::chooseOffset)
                add((if (light.darkTheme) tr(
                    "Dark theme in the dark: yes",
                    "Thème sombre dans le noir : oui",
                ) else tr(
                    "Dark theme in the dark: no",
                    "Thème sombre dans le noir : non",
                )) to {
                    settings.roomLight = light.copy(darkTheme = !light.darkTheme)
                    onBrightnessChanged()
                    brightnessMenu()
                })
            }
        }
        dialog().setTitle(tr("Brightness", "Luminosité"))
            .setItems(entries.map { it.first }.toTypedArray()) { _, which -> entries[which].second() }
            .setNegativeButton(tr("Close", "Fermer"), null)
            .setNeutralButton(tr("Back", "Retour")) { _, _ -> screenMenu() }
            .show()
    }

    private fun chooseOffset() {
        val labels = (-3..3).map { offsetLabel(it) }
        val current = settings.roomLight.offset.coerceIn(-3, 3) + 3
        dialog()
            .setTitle(tr("Brighter or darker", "Plus clair ou plus sombre"))
            .setSingleChoiceItems(labels.toTypedArray(), current) { shown, which ->
                settings.roomLight = settings.roomLight.copy(offset = which - 3)
                shown.dismiss()
                onBrightnessChanged()
                brightnessMenu()
            }
            .setNegativeButton(tr("Cancel", "Annuler"), null)
            .show()
    }

    private fun isNight() = settings.night.isNight(Clock.minuteOfDay(), System.currentTimeMillis())

    private fun nightSummary(): String {
        val night = settings.night
        val hours = tr(
            "${NightSettings.formatTime(night.startMinute)} to ${NightSettings.formatTime(night.endMinute)}",
            "${NightSettings.formatTime(night.startMinute)} à ${NightSettings.formatTime(night.endMinute)}",
        )
        return (if (isNight()) tr("on, ", "actif, ") else "") + if (night.scheduled) hours else tr(
            "no schedule",
            "sans horaires",
        )
    }

    /** Sound and camera are separate, both off until chosen, each explained in one sentence. */
    private fun presenceMenu(): Unit = list(
        tr("Presence", "Présence"),
        buildList {
            add(Entry(tr(
                "Sound: ${onOff(settings.presenceSound)}. The room's loudness is checked on the device and nothing is recorded.",
                "Son : ${onOff(settings.presenceSound)}. Le niveau sonore de la pièce est regardé sur l'appareil et rien n'est enregistré.",
            )) { toggleSound() })
            add(Entry(tr(
                "Camera: ${onOff(settings.presenceCamera)}. A face is looked for in a small picture that is thrown away.",
                "Caméra : ${onOff(settings.presenceCamera)}. Un visage est cherché dans une petite image qui est jetée.",
            )) { toggleCamera() })
            add(Entry(tr(
                "Face the screen to wake: ${onOff(settings.faceToWake)}. " +
                    "The wake phrase counts only when a face looks at the screen.",
                "Face à l'écran pour réveiller : ${onOff(settings.faceToWake)}. " +
                    "Le mot de réveil ne compte que si un visage regarde l'écran.",
            )) { toggleFaceToWake() })
            if (settings.presenceSound || settings.presenceCamera) {
                add(Entry(tr(
                    "Empty room: ${settings.presenceEmptyMinutes} min, then the screen sleeps",
                    "Pièce vide : ${settings.presenceEmptyMinutes} min, puis l'écran se met en veille",
                ), ::chooseEmptyMinutes))
            }
        },
    )

    private fun onOff(enabled: Boolean) = if (enabled) tr("on", "activé") else tr("off", "désactivé")

    private fun toggleSound() {
        if (settings.presenceSound) {
            settings.presenceSound = false
            onHomeChanged(false)
            presenceMenu()
            return
        }
        confirm(
            tr("Presence from sound?", "Présence par le son ?"),
            tr(
                "The device checks how loud the room is, keeps only present or absent, and records or sends nothing.",
                "L'appareil regarde le niveau sonore de la pièce, ne garde que présent ou absent, et n'enregistre ni n'envoie rien.",
            ),
            tr("Enable", "Activer"),
        ) { enablePresence(PresenceChoice.SOUND) }
    }

    private fun toggleCamera() {
        if (settings.presenceCamera) {
            settings.presenceCamera = false
            onHomeChanged(false)
            presenceMenu()
            return
        }
        confirm(
            tr("Presence from the camera?", "Présence par la caméra ?"),
            tr(
                "The device looks for a face in a small picture that is thrown away at once, and nothing is saved or sent.",
                "L'appareil cherche un visage dans une petite image jetée aussitôt, et rien n'est gardé ni envoyé.",
            ),
            tr("Enable", "Activer"),
        ) { enablePresence(PresenceChoice.CAMERA) }
    }

    private fun toggleFaceToWake() {
        if (settings.faceToWake) {
            settings.faceToWake = false
            onHomeChanged(false)
            presenceMenu()
            return
        }
        confirm(
            tr("Face the screen to wake?", "Face à l'écran pour réveiller ?"),
            tr(
                "The wake phrase is accepted only when a face is looking at the screen.",
                "Le mot de réveil n'est accepté que si un visage regarde l'écran.",
            ),
            tr("Enable", "Activer"),
        ) { enablePresence(PresenceChoice.FACE) }
    }

    private fun enablePresence(choice: PresenceChoice) {
        val permission = if (choice == PresenceChoice.SOUND) Manifest.permission.RECORD_AUDIO else Manifest.permission.CAMERA
        val request = if (choice == PresenceChoice.SOUND) PRESENCE_MIC_REQUEST else PRESENCE_CAMERA_REQUEST
        if (activity.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
            pendingPresence = choice
            activity.requestPermissions(arrayOf(permission), request)
            return
        }
        applyPresence(choice)
    }

    /** Called from the activity when a permission dialog closes. */
    fun onPermissionResult(requestCode: Int, granted: Boolean) {
        val waiting = pendingPresence ?: return
        val matches = when (waiting) {
            PresenceChoice.SOUND -> requestCode == PRESENCE_MIC_REQUEST
            PresenceChoice.CAMERA, PresenceChoice.FACE -> requestCode == PRESENCE_CAMERA_REQUEST
        }
        if (!matches) return
        pendingPresence = null
        if (!granted) {
            toast(tr("Permission denied.", "Autorisation refusée."))
            return
        }
        applyPresence(waiting)
    }

    private fun applyPresence(choice: PresenceChoice) {
        when (choice) {
            PresenceChoice.SOUND -> settings.presenceSound = true
            PresenceChoice.CAMERA -> settings.presenceCamera = true
            PresenceChoice.FACE -> settings.faceToWake = true
        }
        onHomeChanged(false)
        presenceMenu()
    }

    private fun chooseEmptyMinutes() {
        val current = settings.presenceEmptyMinutes
        val choices = if (current in PresenceConfig.EMPTY_MINUTES) PresenceConfig.EMPTY_MINUTES
        else (PresenceConfig.EMPTY_MINUTES + current).sorted()
        val labels = choices.map { tr("$it min", "$it min") }
        dialog()
            .setTitle(tr("Empty room", "Pièce vide"))
            .setSingleChoiceItems(labels.toTypedArray(), choices.indexOf(current)) { shown, which ->
                settings.presenceEmptyMinutes = choices[which]
                shown.dismiss()
                onHomeChanged(false)
                presenceMenu()
            }
            .setNegativeButton(tr("Cancel", "Annuler"), null)
            .show()
    }

    private fun nightMenu() {
        val active = isNight()
        val scheduled = settings.night.scheduled
        val entries = listOf<Pair<String, () -> Unit>>(
            (if (active) tr("Leave night mode now", "Sortir du mode nuit maintenant") else tr(
                "Start night mode now",
                "Passer en mode nuit maintenant",
            )) to {
                settings.changeNight { it.force(!active, Clock.minuteOfDay(), System.currentTimeMillis()) }
                onHomeChanged(!active)
            },
            tr("Change the hours", "Changer les horaires") to ::editNightHours,
            (if (scheduled) tr("Turn the schedule off", "Désactiver les horaires") else tr(
                "Turn the schedule on",
                "Activer les horaires",
            )) to {
                settings.changeNight { it.copy(scheduled = !scheduled, forced = null) }
                onHomeChanged(false)
            },
        )
        dialog().setTitle(tr("Night mode", "Mode nuit"))
            .setItems(entries.map { it.first }.toTypedArray()) { _, which -> entries[which].second() }
            .setNegativeButton(tr("Close", "Fermer"), null)
            .show()
    }

    private fun quietSummary(): String {
        val quiet = settings.quiet
        val hours = tr(
            "${NightSettings.formatTime(quiet.startMinute)} to ${NightSettings.formatTime(quiet.endMinute)}",
            "${NightSettings.formatTime(quiet.startMinute)} à ${NightSettings.formatTime(quiet.endMinute)}",
        )
        val on = quiet.active(Clock.minuteOfDay(), System.currentTimeMillis())
        return (if (on) tr("on, ", "actives, ") else "") + if (quiet.scheduled) hours else tr(
            "no schedule",
            "sans horaires",
        )
    }

    private fun quietMenu() {
        val active = settings.quiet.active(Clock.minuteOfDay(), System.currentTimeMillis())
        val scheduled = settings.quiet.scheduled
        val entries = buildList {
            add(tr("Change the hours", "Changer les horaires") to ::editQuietHours)
            add((if (scheduled) tr("Turn the schedule off", "Désactiver les horaires") else tr(
                "Turn the schedule on",
                "Activer les horaires",
            )) to {
                settings.changeQuiet { it.copy(scheduled = !scheduled, forced = null) }
                onHomeChanged(false)
            })
            if (settings.wakeWord && !active) {
                add(tr("Don't listen for…", "Ne pas écouter pendant…") to ::pauseListening)
            }
            if (active) add(tr("Listen again", "Réécouter") to {
                settings.changeQuiet { it.resume(Clock.minuteOfDay(), System.currentTimeMillis()) }
                onHomeChanged(false)
            })
        }
        dialog().setTitle(tr("Quiet hours", "Heures calmes"))
            .setItems(entries.map { it.first }.toTypedArray()) { _, which -> entries[which].second() }
            .setNegativeButton(tr("Close", "Fermer"), null)
            .show()
    }

    private fun editQuietHours() = pickTime(tr(
        "Start of quiet hours",
        "Début des heures calmes",
    ), settings.quiet.startMinute) { start ->
        pickTime(tr("End of quiet hours", "Fin des heures calmes"), settings.quiet.endMinute) { end ->
            settings.changeQuiet { it.copy(scheduled = true, startMinute = start, endMinute = end, forced = null) }
            onHomeChanged(false)
        }
    }

    private fun pauseListening() {
        val choices = listOf(
            tr("30 minutes", "30 minutes") to QuietHours.THIRTY_MINUTES,
            tr("1 hour", "1 heure") to QuietHours.ONE_HOUR,
            tr("2 hours", "2 heures") to QuietHours.TWO_HOURS,
        )
        dialog().setTitle(tr("Don't listen for…", "Ne pas écouter pendant…"))
            .setItems(choices.map { it.first }.toTypedArray()) { _, which ->
                settings.changeQuiet { it.pause(choices[which].second, System.currentTimeMillis()) }
                onHomeChanged(false)
            }
            .setNegativeButton(tr("Cancel", "Annuler"), null)
            .show()
    }

    private fun editNightHours() = pickTime(tr(
        "Start of the night",
        "Début de la nuit",
    ), settings.night.startMinute) { start ->
        pickTime(tr("End of the night", "Fin de la nuit"), settings.night.endMinute) { end ->
            settings.changeNight { it.copy(scheduled = true, startMinute = start, endMinute = end, forced = null) }
            onHomeChanged(false)
        }
    }

    private fun pickTime(title: String, minute: Int, done: (Int) -> Unit) {
        TimePickerDialog(
            activity, android.R.style.Theme_Material_Light_Dialog_Alert,
            { _, hours, minutes -> done(hours * 60 + minutes) }, minute / 60, minute % 60, true,
        ).apply { setTitle(title) }.show()
    }

    private fun removeFrame() = confirm(tr("Remove the photos?", "Retirer les photos ?"), tr(
        "The photo frame will no longer show.",
        "Le cadre photo ne s'affichera plus.",
    ), tr("Remove", "Retirer")) {
        FrameStore.clear(activity)
        onHomeChanged(false)
    }

    private fun enableCamera() = confirm(
        tr("Enable photos?", "Activer les photos ?"),
        tr(
            "A “Look at this” button appears on the home screen, and Muse will be able to ask for a photo. " +
                "Either way, nothing is taken or sent unless you touch “Take the photo” then “Send”.",
            "Un bouton « Regarde ça » apparaît à l'accueil, et Muse pourra demander une photo. Dans les deux cas, " +
                "rien n'est pris ni envoyé sans que vous touchiez « Prendre la photo » puis « Envoyer ».",
        ),
        tr("Enable", "Activer"),
    ) {
        if (activity.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            activity.requestPermissions(arrayOf(Manifest.permission.CAMERA), CAMERA_PERMISSION_REQUEST)
        }
        allowCamera(true)
    }

    /** The session reopens to declare, or remove, the photo command. */
    private fun allowCamera(allowed: Boolean) {
        settings.cameraAllowed = allowed
        onHomeChanged(false)
        service(GadgetService.ACTION_PAIRING_CHANGED)
        toast(if (allowed) tr(
            "Photos enabled.",
            "Photos activées.",
        ) else tr("Photos disabled.", "Photos désactivées."))
    }

    private fun enableBluetooth() = confirm(
        tr("Allow Bluetooth?", "Autoriser le Bluetooth ?"),
        tr(
            "Muse will be able to see the Bluetooth devices around the Portal. To connect to a new one, it " +
                "will ask for your approval on screen. Android requires the “location” permission for scans.",
            "Muse pourra voir les appareils Bluetooth autour du Portal. Pour se connecter à un nouvel objet, " +
                "il demandera votre accord à l'écran. Android exige l'autorisation « position » pour les recherches.",
        ),
        tr("Allow", "Autoriser"),
    ) {
        if (activity.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            activity.requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION), LOCATION_PERMISSION_REQUEST)
        }
        allowBluetooth(true)
    }

    /** The session reopens to declare, or remove, the Bluetooth commands. */
    private fun allowBluetooth(allowed: Boolean) {
        settings.bluetoothAllowed = allowed
        if (!allowed) BleCentral.closeAll()
        service(GadgetService.ACTION_PAIRING_CHANGED)
        toast(if (allowed) tr("Muse may use Bluetooth.", "Muse peut utiliser le Bluetooth.") else tr(
            "Muse may no longer use Bluetooth.",
            "Muse ne peut plus utiliser le Bluetooth.",
        ))
    }

    private fun forgetBluetooth() = confirm(
        tr("Forget these devices?", "Oublier ces objets ?"),
        settings.bluetoothDevices.entries.joinToString("\n") { tr(
            "${it.value.ifEmpty { "No name" }}  ${it.key}",
            "${it.value.ifEmpty { "Sans nom" }}  ${it.key}",
        ) },
        tr("Forget", "Oublier"),
    ) {
        BleCentral.closeAll()
        settings.forgetBluetoothDevices()
    }

    private fun chooseSensitivity() {
        val labels = SENSITIVITIES.map { it.first.replaceFirstChar(Char::uppercase) + tr(": ", " : ") + it.second }
        dialog().setTitle(tr("“Hey Muse” sensitivity", "Sensibilité de « Hey Muse »"))
            .setSingleChoiceItems(labels.toTypedArray(), settings.wakeSensitivity) { shown, which ->
                settings.wakeSensitivity = which
                shown.dismiss()
                onWakeWordChanged()
            }
            .setNegativeButton(tr("Cancel", "Annuler"), null)
            .show()
    }

    private fun verifyChoice(): VerifyChoice {
        var best = VERIFY_CHOICES.first()
        var distance = Float.MAX_VALUE
        for (choice in VERIFY_CHOICES) {
            val gap = abs(choice.threshold - settings.wakeVerifyThreshold)
            if (gap < distance) {
                distance = gap
                best = choice
            }
        }
        return best
    }

    private fun toggleWakeVerify() {
        if (settings.wakeVerify) {
            settings.wakeVerify = false
            onWakeWordChanged()
            voiceMenu()
            return
        }
        confirm(
            tr("Check the phrase with a trained model?", "Vérifier la phrase avec un modèle entraîné ?"),
            tr(
                "Vosk still has to hear the phrase. A small model trained for it then has to agree, or the call " +
                    "does not open. With no compatible model on this device, the phrase does not wake at all. " +
                    "The model stays on the device and is not part of the app. Turn this off to use Vosk alone.",
                "Vosk doit toujours entendre la phrase. Un petit modèle entraîné pour elle doit ensuite " +
                    "confirmer, sinon l'appel ne s'ouvre pas. Sans modèle compatible sur cet appareil, la phrase " +
                    "ne réveille plus du tout. Le modèle reste sur l'appareil et ne fait pas partie de " +
                    "l'application. Désactivez pour revenir à Vosk seul.",
            ),
            tr("Enable", "Activer"),
        ) {
            settings.wakeVerify = true
            onWakeWordChanged()
            voiceMenu()
        }
    }

    private fun chooseVerifyThreshold() {
        val labels = VERIFY_CHOICES.map { choice ->
            choice.name.replaceFirstChar(Char::uppercase) + tr(": ", " : ") + choice.detail
        }
        dialog().setTitle(tr("Trained-check threshold", "Seuil de la vérification"))
            .setSingleChoiceItems(labels.toTypedArray(), VERIFY_CHOICES.indexOf(verifyChoice())) { shown, which ->
                settings.wakeVerifyThreshold = VERIFY_CHOICES[which].threshold
                shown.dismiss()
                onWakeWordChanged()
            }
            .setNegativeButton(tr("Cancel", "Annuler"), null)
            .show()
    }

    private fun setWakeWord(enabled: Boolean) {
        settings.wakeWord = enabled
        onWakeWordChanged()
    }

    private fun enableQuickPhrases() {
        if (!PhraseWake.available(activity)) {
            toast(tr(
                "This needs a speech model. Run tools/prepare-wake-phrase.sh, then build again.",
                "Il faut un modèle de parole. Lancez tools/prepare-wake-phrase.sh, puis reconstruisez.",
            ))
            voiceMenu()
            return
        }
        confirm(
            tr("Listen for “stop” while a sound plays?", "Écouter « stop » pendant un son ?"),
            tr(
                "While an alarm, a timer or a spoken reply plays, the microphone listens on the device for " +
                    "“stop” or “snooze”. Nothing is sent. Listening ends when the sound ends. " +
                    "“Snooze” waits for the time chosen under Alarm snooze.",
                "Pendant une alarme, un minuteur ou une réponse lue, le micro écoute sur l'appareil " +
                    "« stop », « arrête », « tais-toi » ou « encore cinq minutes ». Rien n'est envoyé. " +
                    "L'écoute s'arrête avec le son. « Encore cinq minutes » attend le délai choisi sous " +
                    "Répétition de l'alarme.",
            ),
            tr("Enable", "Activer"),
        ) {
            if (activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                activity.requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), WAKE_PERMISSION_REQUEST)
            }
            settings.quickPhrases = true
            onQuickPhraseChanged()
            voiceMenu()
        }
    }

    private fun chooseSnooze() {
        val names = QuickPhrase.MINUTES.map { "$it minutes" }
        val current = QuickPhrase.MINUTES.indexOf(settings.snoozeMinutes).coerceAtLeast(0)
        dialog().setTitle(tr("Alarm snooze", "Répétition de l'alarme"))
            .setSingleChoiceItems(names.toTypedArray(), current) { shown, which ->
                settings.snoozeMinutes = QuickPhrase.MINUTES[which]
                shown.dismiss()
                onQuickPhraseChanged()
                voiceMenu()
            }
            .setNegativeButton(tr("Cancel", "Annuler"), null)
            .show()
    }

    private fun chooseWake() = list(
        tr("Wake words", "Mot de réveil"),
        listOf(
            Entry(tr("“Hey Muse” (English)", "« Hey Muse » (anglais)")) { useWake(null) },
            Entry(tr("A phrase of your choice…", "Une phrase de votre choix…"), ::editWakePhrase),
        ),
    )

    private fun editWakePhrase() {
        val name = settings.museName?.lowercase() ?: "muse"
        val builder = dialog()
        // The dialog's own context: dark text on its white background.
        val input = EditText(builder.context).apply {
            setText(settings.wakePhrase ?: WakePhrase.clean("dis $name") ?: "dis muse")
            setSingleLine()
        }
        builder
            .setTitle(tr("Your wake phrase", "Votre phrase de réveil"))
            .setMessage(tr(
                "Two to four words in the language of the speech model (French unless you built another). Longer " +
                    "and less common phrases wake by mistake less often.",
                "Deux à quatre mots dans la langue du modèle vocal (le français, sauf si vous en avez installé un " +
                    "autre). Une phrase longue et peu courante se déclenche moins souvent par erreur.",
            ))
            .setView(input)
            .setPositiveButton(tr("Use", "Utiliser")) { _, _ -> checkWakePhrase(input.text.toString()) }
            .setNegativeButton(tr("Cancel", "Annuler"), null)
            .show()
    }

    private fun checkWakePhrase(typed: String) {
        val phrase = WakePhrase.clean(typed)
            ?: return toast(tr("Two to four words, letters only.", "Deux à quatre mots, sans chiffres."))
        thread(name = "wake-phrase") {
            val unknown = try {
                PhraseWake.unknownWords(activity.applicationContext, phrase)
            } catch (e: IOException) {
                null
            }
            activity.runOnUiThread {
                when {
                    unknown == null -> toast(tr("The speech model is unreadable.", "Le modèle vocal est illisible."))
                    unknown.isNotEmpty() -> toast(tr(
                        "Unknown to the model: ${unknown.joinToString()}. Write it with words that sound alike.",
                        "Mots inconnus du modèle : ${unknown.joinToString()}. Écrivez-les avec des mots qui sonnent pareil.",
                    ))
                    else -> useWake(phrase)
                }
            }
        }
    }

    private fun useWake(phrase: String?) {
        settings.wakePhrase = phrase
        onWakeWordChanged()
        toast(tr("Say “${settings.wakeName}”.", "Dites « ${settings.wakeName} »."))
    }

    private fun enableWakeWord() = confirm(
        tr("Enable “${settings.wakeName}”?", "Activer « ${settings.wakeName} » ?"),
        tr(
            "While this screen is shown, the microphone listens for the words on the Portal, without " +
                "sending anything. When it hears them, a call opens and sound goes to Muse. It closes after 20 " +
                "s without a request. It can get it wrong, up to about ten times a day.",
            "Tant que cet écran est affiché, le micro écoute le mot sur le Portal, sans rien envoyer. " +
                "Quand il l'entend, un appel s'ouvre et le son part vers Muse. Il se ferme après 20 s sans demande. " +
                "Il peut se tromper, jusqu'à une dizaine de fois par jour.",
        ),
        tr("Enable", "Activer"),
    ) {
        if (activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            activity.requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), WAKE_PERMISSION_REQUEST)
        }
        setWakeWord(true)
    }

    /** Opens the Android setting: it is up to the user to turn it on. */
    private fun allowBootScreen() = confirm(
        tr("Screen at startup", "Écran au démarrage"),
        tr(
            "To open on its own after a reboot, the app needs “Display over other apps”. It draws nothing " +
                "over other apps.",
            "Pour s'ouvrir seule après un redémarrage, l'app a besoin de « Afficher par-dessus les autres " +
                "applications ». Elle ne dessine rien par-dessus les autres apps.",
        ),
        tr("Open the setting", "Ouvrir le réglage"),
    ) {
        val target = Uri.parse("package:${activity.packageName}")
        try {
            activity.startActivity(Intent(SystemSettings.ACTION_MANAGE_OVERLAY_PERMISSION, target))
        } catch (e: ActivityNotFoundException) {
            toast(tr(
                "This setting is not available on the Portal.",
                "Ce réglage n'est pas disponible sur le Portal.",
            ))
        }
    }

    /** The token is masked, never shown again or logged. */
    private fun editToken() {
        val builder = dialog()
        val input = EditText(builder.context).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            hint = "mgst_…"
        }
        val current = secrets.sdkToken
        builder
            .setTitle(tr("Muse SDK token", "Jeton SDK Muse"))
            .setMessage(tr(
                "gadgets.muse.ai > Settings > SDK tokens.\nCurrent token: ${SdkToken.fingerprint(current)}.",
                "gadgets.muse.ai > Settings > SDK tokens.\nJeton actuel : ${SdkToken.fingerprint(current)}.",
            ))
            .setView(input)
            .setPositiveButton(tr("Save", "Enregistrer")) { _, _ ->
                val token = input.text.toString().trim()
                if (!SdkToken.isValid(token)) {
                    toast(tr(
                        "Token not saved: unexpected format (${token.length} characters).",
                        "Jeton non enregistré : format inattendu (${token.length} caractères).",
                    ))
                } else {
                    secrets.sdkToken = token
                    toast(if (secrets.sdkToken == token) tr("Token saved.", "Jeton enregistré.") else tr(
                        "Encrypted storage failed.",
                        "Échec du stockage chiffré.",
                    ))
                }
            }
            .setNegativeButton(tr("Cancel", "Annuler"), null)
            .apply {
                if (current != null) setNeutralButton(tr("Erase", "Effacer")) { _, _ -> secrets.sdkToken = null }
            }
            .show()
    }

    private fun editUrl() {
        val builder = dialog()
        val input = EditText(builder.context).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            // Android 10 does not resolve .local names: an IP address is needed.
            hint = "http://192.168.1.50:8123"
            setText(settings.dashboardUrl.takeIf { it != Settings.WELCOME_URL }.orEmpty())
        }
        builder
            .setTitle(tr("Dashboard address", "Adresse du tableau de bord"))
            .setMessage(tr(
                "Leave empty to go back to the home page.",
                "Laisser vide pour revenir à la page d'accueil.",
            ))
            .setView(input)
            .setPositiveButton(tr("Save", "Enregistrer")) { _, _ ->
                val text = input.text.toString().trim()
                val uri = Uri.parse(text)
                if (text.isEmpty()) {
                    settings.dashboardUrl = Settings.WELCOME_URL
                } else if (uri.scheme in listOf("http", "https") && !uri.host.isNullOrEmpty()) {
                    settings.dashboardUrl = text
                } else {
                    toast(tr(
                        "The address must start with http:// or https://",
                        "L'adresse doit commencer par http:// ou https://",
                    ))
                    return@setPositiveButton
                }
                reload()
            }
            .setNegativeButton(tr("Cancel", "Annuler"), null)
            .show()
    }

    private fun showInfo() {
        val version = activity.packageManager.getPackageInfo(activity.packageName, 0).versionName
        val webView = WebView.getCurrentWebViewPackage()?.versionName ?: tr("unknown", "inconnue")
        val pairing = secrets.pairing?.let {
            val date = DateFormat.getDateTimeInstance().format(Date(it.accessTokenSavedAt * 1000))
            tr("yes (${it.nodeId}), tokens checked on $date", "oui (${it.nodeId}), jetons vérifiés le $date")
        } ?: tr("no", "non")
        val lines = listOf(
            tr(
                "Version: $version (build ${Updater.installedBuild(activity)})",
                "Version : $version (numéro ${Updater.installedBuild(activity)})",
            ),
            tr(
                "Bluetooth pairing name: ${settings.identity().bleName}",
                "Nom Bluetooth d'appairage : ${settings.identity().bleName}",
            ),
            tr("Paired with Muse: $pairing", "Appairé à Muse : $pairing"),
            tr("Muse session: ${MuseStatus.text}", "Session Muse : ${MuseStatus.text}"),
            tr(
                "Screen for Muse: ${if (settings.screenAllowed) "allowed" else "not allowed"}",
                "Écran pour Muse : ${if (settings.screenAllowed) "autorisé" else "interdit"}",
            ),
            tr(
                "Photos: ${if (settings.cameraAllowed) "enabled" else "disabled"}",
                "Photos : ${if (settings.cameraAllowed) "activées" else "désactivées"}",
            ),
            tr(
                "Bluetooth for Muse: ${if (settings.bluetoothAllowed) "allowed" else "not allowed"}",
                "Bluetooth pour Muse : ${if (settings.bluetoothAllowed) "autorisé" else "interdit"}",
            ),
            tr(
                "${settings.wakeName}: ${if (settings.wakeWord) "on" else "off"}",
                "${settings.wakeName} : ${if (settings.wakeWord) "activé" else "désactivé"}",
            ),
            tr(
                "“Stop” while a sound plays: ${if (settings.quickPhrases) "on" else "off"}",
                "« Stop » pendant un son : ${if (settings.quickPhrases) "activé" else "désactivé"}",
            ),
            tr(
                "SDK token: ${SdkToken.fingerprint(secrets.sdkToken)}",
                "Jeton SDK : ${SdkToken.fingerprint(secrets.sdkToken)}",
            ),
            tr(
                "Screen at startup: ${if (SystemSettings.canDrawOverlays(activity)) "allowed" else "not allowed"}",
                "Écran au démarrage : ${if (SystemSettings.canDrawOverlays(activity)) "autorisé" else "non autorisé"}",
            ),
            tr(
                "Encrypted storage: ${if (secrets.selfCheck()) "working" else "failing"}",
                "Stockage chiffré : ${if (secrets.selfCheck()) "fonctionne" else "en échec"}",
            ),
            tr("WebView: $webView", "WebView : $webView"),
            tr("Address: ${settings.dashboardUrl}", "Adresse : ${settings.dashboardUrl}"),
        )
        fun text(server: String) = (lines + tr(
            "Muse server: $server",
            "Serveur Muse : $server",
        )).joinToString("\n")
        val shown = dialog().setTitle(tr(
            "Information",
            "Informations",
        )).setMessage(text(tr("testing…", "test en cours…")))
            .setPositiveButton("OK", null).show()
        thread(name = "muse-probe") {
            val result = try {
                MuseHttp.api(activity).probe()
            } catch (e: Exception) {
                tr("TLS unavailable (${e.javaClass.simpleName})", "TLS indisponible (${e.javaClass.simpleName})")
            }
            activity.runOnUiThread { if (shown.isShowing) shown.setMessage(text(result)) }
        }
    }
}
