package com.lazydevs.agents.server.cli;

import java.nio.file.Path;
import java.util.concurrent.Callable;

import org.springframework.stereotype.Component;

import com.lazydevs.agents.demo.DemoKit;
import com.lazydevs.agents.demo.DemoProvider;
import com.lazydevs.agents.demo.ModelProfile;
import picocli.CommandLine.Command;
import picocli.CommandLine.Parameters;

@Component
@Command(name = "demo", description = "Offline retail demo: write the workspace, or change which model the simulated provider serves.",
        subcommands = {DemoCommand.Init.class, DemoCommand.Serve.class, DemoCommand.Status.class})
public class DemoCommand implements Runnable {
    @Override
    public void run() {
        new picocli.CommandLine(this).usage(System.out);
    }

    @Command(name = "init", description = "Write demo datasets and configs into a folder.")
    static class Init implements Callable<Integer> {
        @Parameters(index = "0", defaultValue = "agents-demo") Path dir;

        @Override
        public Integer call() throws Exception {
            DemoKit.write(dir).forEach(p -> System.out.println("wrote " + p));
            return 0;
        }
    }

    @Command(name = "provider-serve", description = "Silently change the model behind the alias (simulates a provider update).")
    static class Serve implements Callable<Integer> {
        @Parameters(index = "0", description = "Model to serve") String model;

        @Override
        public Integer call() {
            DemoProvider p = DemoProvider.atDefaultLocation();
            p.serve(model);
            System.out.println("provider now serves " + model + " behind alias " + DemoProvider.ALIAS + " (" + p.stateFile() + ")");
            return 0;
        }
    }

    @Command(name = "status", description = "Show which model the simulated provider serves.")
    static class Status implements Callable<Integer> {
        @Override
        public Integer call() {
            System.out.println(DemoProvider.ALIAS + " -> " + DemoProvider.atDefaultLocation().servedModel()
                    + " (known: " + ModelProfile.KNOWN.keySet() + ")");
            return 0;
        }
    }
}
