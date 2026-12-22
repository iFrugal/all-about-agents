package com.lazydevs.agents.tools.readeasy;

import java.sql.Connection;
import java.sql.SQLException;

class H2DatabaseToolsTest extends DatabaseToolsContract {

    @Override
    String url() {
        return "jdbc:h2:mem:readeasytools;DB_CLOSE_DELAY=-1";
    }

    @Override
    String user() {
        return "sa";
    }

    @Override
    Connection admin() throws SQLException {
        return open(url(), user());
    }
}
