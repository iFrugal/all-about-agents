package dev.agentrel.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import dev.agentrel.app.service.EvalService;
import dev.agentrel.app.store.ResultStore;
import dev.agentrel.core.model.ExperimentResult;
import dev.agentrel.core.run.Runner;
import dev.agentrel.demo.DemoKit;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:evalsvc;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "aeval.home=${java.io.tmpdir}/aeval-test"})
class EvalServiceTest {

    @Autowired EvalService eval;
    @Autowired ResultStore store;

    @TempDir Path dir;

    @Test
    void runsStoresAndReloadsAnExperiment() throws Exception {
        DemoKit.write(dir);
        var p = eval.prepare(dir.resolve("security.yaml"));
        ExperimentResult r = eval.run("default", p, Runner.Listener.NONE);
        ExperimentResult back = store.find("default", r.id()).orElseThrow();
        assertThat(back.summary()).isEqualTo(r.summary());
        assertThat(back.stamp()).isEqualTo(r.stamp());
        assertThat(back.results()).hasSameSizeAs(r.results());
        assertThat(back.results().get(0).scores().keySet()).containsExactly("injection", "end_state");
        assertThat(store.find("other-tenant", r.id())).isEmpty();
        store.setBaseline("default", "sec", r.id());
        assertThat(store.baseline("default", "sec")).contains(r.id());
        assertThat(eval.injectionScorers(p)).containsExactly("injection");
    }
}
