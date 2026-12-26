package mihon.feature.translate

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class SoundWordsTest {

    private val sounds = RegressionSet.costs.sounds

    private fun areSounds(vararg texts: String) = texts.filterNot(sounds::areAll).shouldBeEmpty()

    private fun areSaid(vararg texts: String) = texts.filter(sounds::areAll).shouldBeEmpty()

    @Test
    fun `what the list has is a sound, in any form and with any mark`() {
        areSounds("CLICK", "WHEEZE!", "BONK!", "SWAY...", "*Sip*", "tremble", "BA-DUMP")
        areSounds("RATTLING", "GLANCING", "SLAMMED", "MURMURS", "STARTLED")
        areSounds("CLICK CLICK CLICK", "DING DONG", "Ding dong Ding dong", "THUMPTHUMP THUMP")
        // Drawn out
        areSounds("CREEEAK", "BLUSHHH", "BOOOOM", "sighhhh")
    }

    @Test
    fun `cries and laughter are sounds`() {
        areSounds("WAAA", "WAAAH-", "AAAAHHHH!!", "KYAAA", "Kya", "GYAAA", "Uwahh", "WOAAAHH", "OHHH...")
        areSounds("UOOOH", "EEK!", "EEEEEK!", "UUUGH", "fueee~", "NNN", "SHHHH", "GRRR", "miiin")
        areSounds("HAHA...", "HA, HA, HA!", "EHEHE~", "HEH HEH", "GAHAHAHA", "UEHEHE...", "TEEHEE", "AH AH AH AH")
        // One of many drawn about a laughing head, and what no list can have
        areSounds("HA", "heh", "GURRRR...", "ERKKKKK!")
    }

    @Test
    fun `a cry drawn so wide that it is read as two words is a sound`() {
        areSounds("NAA AAA", "GOO OOOH")
        areSaid("NAA AAA!", "NAA", "NO OOO", "SEE A", "TOO OLD")
    }

    @Test
    fun `what is said is none, however long it is drawn out`() {
        areSaid("HEY!", "Heeeey, Senseeeey!", "NOOOO!", "YESSS", "WHYYY", "WHAAAT?!", "MOOOM", "SOOO...")
        areSaid("Me too!", "Phew", "AH!", "OH...", "HA!", "Eh?", "Huh?", "HMMM...", "Aha!", "Uh huh")
        areSaid("STOPPPP", "YESSSS!", "Heh.", "THANKKK")
        areSaid("GET OUT", "CLICK THE BUTTON", "STEP BACK", "THUD THUD THUD WHAT", "CLICK CLACK BOOM")
    }

    @Test
    fun `what somebody does or feels is drawn as a sound is, but for a mark that says it`() {
        areSounds(
            "SHY", "reach", "PALE", "Worry....", "Humid~", "EXCITED EXCITED", "NOISY NOISY", "Kneels", "GOOSE BUMPS",
        )
        areSounds("puts on~", "FLOATS UP", "PEEKS BACK", "EXTREMELY CONFUSED", "FALLS THUMP")
        areSaid("JERK!", "RUN!", "Hide.", "Nervous?", "BLOCK, BLOCK")
        // Written on a scrap of paper, or called out
        areSounds("WALKING", "STANDS UP")
        areSaid("Run", "HIDE", "STAND", "WALK", "EMPTY")
        // An order may lack its mark, and these say who or what
        areSaid("PICK UP", "SIT UP", "RUN AWAY", "WAIT HERE", "EXTREMELY", "UP", "I REACH", "SO HAPPY")
    }

    @Test
    fun `a translator's note, a number and nothing at all are none`() {
        areSaid("SFX: DASH", "SFX:DSSSHH", "SFX, dash!", "BAM 2", "70000", "...", "")
    }

    @Test
    fun `listed sounds have a name in Ukrainian`() {
        val names = java.io.File("src/main/assets/${SoundWords.UKRAINIAN_ASSET}").readLines()
            .associate { line -> line.split('\t').let { (word, name) -> word to name } }
        val list = java.io.File("src/main/assets/${SoundWords.ASSET}").readLines().toSet()
        // What somebody does or feels is translated in a bubble, as any word
        names.keys shouldBe list.filterNot { it.endsWith("*") }.toSet()
        val all = SoundWords { list }
        all.named("Pant...", names) shouldBe "Хекає..."
        all.named("RATTLING, RATTLE!", names) shouldBe "ТОРОХ, ТОРОХ!"
        all.named("KA-CHAK", names) shouldBe "КЛАЦ"
        all.named("CREEEAK", names) shouldBe "СКРИП"
        all.named("SFX: tremble, tremble", names) shouldBe "SFX: тремтить, тремтить"
        // One nobody named, a cry, and what is no sound
        all.named("KYAAA", names) shouldBe null
        all.named("Turn around", names) shouldBe null
    }
}
