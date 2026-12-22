package com.lazydevs.agents.server.cli;

import java.nio.file.Path;
import java.util.concurrent.Callable;

import org.springframework.stereotype.Component;

import com.lazydevs.agents.eval.security.AuditLog;
import picocli.CommandLine.Command;
import picocli.CommandLine.Parameters;

@Component
@Command(name = "audit-verify", description = "Verify the hash chain of an audit log. Exit 1 if it was tampered with.")
public class AuditCommand implements Callable<Integer> {
    @Parameters(index = "0") Path file;

    @Override
    public Integer call() throws Exception {
        var v = AuditLog.verify(file);
        System.out.println(v.intact() ? "intact: " + v.entries() + " entries" : "TAMPERED: " + v.problem());
        return v.intact() ? 0 : 1;
    }
}
