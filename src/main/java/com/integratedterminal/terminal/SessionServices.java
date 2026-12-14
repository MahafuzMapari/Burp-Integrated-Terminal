package com.integratedterminal.terminal;

import com.integratedterminal.config.ConfigurationManager;
import com.integratedterminal.privilege.PrivilegeManager;
import com.integratedterminal.process.ProcessManager;
import com.integratedterminal.theme.ThemeManager;
import com.integratedterminal.utils.LoggingManager;

import java.util.concurrent.ScheduledExecutorService;

/** Shared collaborators handed to every session. Holds no session state. */
public record SessionServices(ProcessManager processes, PrivilegeManager privileges, ThemeManager themes,
                              ConfigurationManager config, LoggingManager log, ScheduledExecutorService scheduler,
                              ScrollbackBudget scrollback) {
    public SessionServices(ProcessManager processes, PrivilegeManager privileges, ThemeManager themes,
                           ConfigurationManager config, LoggingManager log, ScheduledExecutorService scheduler) {
        this(processes, privileges, themes, config, log, scheduler, new ScrollbackBudget());
    }
}
