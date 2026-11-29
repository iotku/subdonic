package net.iotku.subdonic;

import net.iotku.subdonic.bot.TestBot;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

// Placeholder values so the context loads without a .env (e.g. in CI); nothing connects to them
@SpringBootTest(properties = {
		"discord.token=test-token",
		"subsonic.url=http://localhost:4040",
		"subsonic.user=test-user",
		"subsonic.pass=test-pass"
})
@Import(TestBot.class)
class SubdonicApplicationTests {

	@Test
	void contextLoads() {
	}

}
