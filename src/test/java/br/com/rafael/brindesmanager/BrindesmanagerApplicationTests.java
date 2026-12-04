package br.com.rafael.brindesmanager;

import br.com.rafael.brindesmanager.service.XbzCatalogScheduler;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;

import static org.assertj.core.api.Assertions.assertThat;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest
class BrindesmanagerApplicationTests {

	@Autowired ApplicationContext context;

	@Test
	void automaticXbzSyncIsDisabledByDefault() {
		assertThat(context.getBeansOfType(XbzCatalogScheduler.class)).isEmpty();
	}

}
