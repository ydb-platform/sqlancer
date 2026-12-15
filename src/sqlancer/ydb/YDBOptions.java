package sqlancer.ydb;

import java.util.Arrays;
import java.util.List;

import com.beust.jcommander.Parameter;
import com.beust.jcommander.Parameters;

import sqlancer.DBMSSpecificOptions;

@Parameters(commandDescription = "YDB (YQL)")
public class YDBOptions implements DBMSSpecificOptions<YDBOracleFactory> {

    public static final String DEFAULT_URL = "jdbc:ydb:grpc://localhost:2136/local";

    public static final String DEFAULT_PATH_PREFIX = "sqlancer";

    @Parameter(names = "--url", description = "JDBC URL of the YDB database. Pass credentials only as a file reference (tokenFile=...), never as a value")
    public String url = DEFAULT_URL;

    @Parameter(names = "--path-prefix", description = "Directory (relative to the database root) under which SQLancer databases are created; each SQLancer database is the directory <path-prefix>/<database name>")
    public String pathPrefix = DEFAULT_PATH_PREFIX;

    @Parameter(names = "--column-table-probability", description = "Probability that a generated table is column-oriented (STORE = COLUMN)")
    public double columnTableProbability = 0.5;

    @Parameter(names = "--oracle")
    public List<YDBOracleFactory> oracles = Arrays.asList(YDBOracleFactory.WHERE);

    @Override
    public List<YDBOracleFactory> getTestOracleFactory() {
        return oracles;
    }

}
