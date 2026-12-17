package mpvcensor;

import org.jetbrains.annotations.NotNull;

import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;

public class Main {

	public static void main(@NotNull String[] args) throws Exception {
		// Print help message
		if (args.length > 0 && (args[0].equals("-h") || args[0].equals("--help")))
			printHelpMessageAndExit();

		// Default values for command-line arguments
		//String CONFIG_FILENAME = "src/test/resources/test-ontology/configTest.ini";
		String CONFIG_FILENAME = "config.ini";
		//String CONFIG_FILENAME = "src/test/resources/owl2bench/config.ini";

		Configuration config;

		try {
			config = new Configuration(CONFIG_FILENAME);

			// check inputPath
			File resourcesDir = new File(config.inputPath);

			if (!resourcesDir.exists())
				throw new IllegalArgumentException("resourcesPath does not exist: " + config.inputPath);

			if (!resourcesDir.isDirectory())
				throw new IllegalArgumentException("resourcesPath is not a directory: " + config.inputPath);

			// check the policy file
			File policyFile = new File(resourcesDir, config.policyFilename);

			if (!policyFile.exists())
				throw new IllegalArgumentException("policyFilename does not exist: " + policyFile.getPath());

			if (!policyFile.isFile())
				throw new IllegalArgumentException("policyFilename is not a file: " + policyFile.getPath());

			// check the ontology file
			File ontologyFile = new File(resourcesDir, config.ontologyFilename);

			if (!ontologyFile.exists())
				throw new IllegalArgumentException("ontologyFilename does not exist: " + ontologyFile.getPath());

			if (!ontologyFile.isFile())
				throw new IllegalArgumentException("ontologyFilename is not a file: " + ontologyFile.getPath());

			// check the query file
			File queryFile = new File(resourcesDir, config.queryFilename);

			if (!queryFile.exists())
				throw new IllegalArgumentException("testQueryFilename does not exist: " + queryFile.getPath());

			if (!queryFile.isFile())
				throw new IllegalArgumentException("testQueryFilename is not a file: " + queryFile.getPath());

		} catch (IllegalArgumentException e) {
			System.err.println("CONFIG ERROR: " + e.getMessage());
			System.err.println("Please fix config.ini and retry.");
			System.exit(1);
			return;
		} catch (Exception e) {
			System.err.println("ERROR while loading configuration:");
			e.printStackTrace();
			System.exit(1);
			return;
		}

		boolean STORE_LOG = true;
		String MODE = "query";
		String ALG = null;
		boolean ALLOW_DATA_PROPERTIES = true;
		boolean OPTIMIZE = false;

		// Read command-line arguments
		for (String arg : args) {
			if (arg.startsWith("-sl:")) STORE_LOG = !arg.substring(4).equalsIgnoreCase("false");
			else if (arg.startsWith("-c:")) CONFIG_FILENAME = arg.substring(3);
			else if (arg.startsWith("-m:")) MODE = arg.substring(3).toLowerCase();   // query/censor/both
			else if (arg.startsWith("-a:")) ALG = arg.substring(3).toUpperCase();    // MPV/AMPV
			else if (arg.startsWith("-dp:")) ALLOW_DATA_PROPERTIES = Boolean.parseBoolean(arg.substring(4));
			else if (arg.startsWith("-opt:")) OPTIMIZE = Boolean.parseBoolean(arg.substring(5));
			else if (arg.equals("-h") || arg.equals("--help")) printHelpMessage();
		}
		if (ALG == null) {
			System.err.println("ERROR: missing -a:MPV|AMPV (mandatory).");
			printHelpMessageAndExit();
		}

		if (STORE_LOG) Logger.setLogPath(config.inputPath);
		Logger.setLogLevel(Logger.INFO);

		// --- CENSOR (if requested) ---
		if (MODE.equals("censor") || MODE.equals("both")) {
			if (ALG.equals("AMPV")) {
				AMPVCensor ampvCensor = new AMPVCensor(config, ALLOW_DATA_PROPERTIES, OPTIMIZE);
				ampvCensor.computeAMPVCensor(config);
			} else if (ALG.equals("MPV")) {
				MPVCensor mpvCensor = new MPVCensor(config, ALLOW_DATA_PROPERTIES, OPTIMIZE);
				mpvCensor.computeMPVCensor(config);
			} else {
				throw new IllegalArgumentException("Invalid algorithm: " + ALG);
			}
		}

		// --- QUERY (if requested) ---
		if (MODE.equals("query") || MODE.equals("both")) {
			QueryExecutor executor = new QueryExecutor(config);

			int RUNS = 3;
			String dbName = config.dbName + "_clone";

			try (Connection conn = DriverManager.getConnection(
					"jdbc:mysql://localhost/" + dbName + "?serverTimezone=UTC",
					config.dbUser,
					config.dbPassword)) {

				executor.sqlExecution(conn); // warm-up

				long totalTimeNs = 0;
				long answers = -1;

				for (int r = 0; r < RUNS; r++) {
					long[] res = executor.sqlExecution(conn);
					totalTimeNs += res[0];
					answers = res[1];
				}

				double avgTimeMs = totalTimeNs / (double) RUNS / 1_000_000.0;

				System.out.printf("MODE=%s ALG=%s avgTime=%.3f ms answers=%d%n",
						MODE, ALG, avgTimeMs, answers);
			}
		}

		Logger.info("Done");
	}

	public static void printHelpMessage() {
		System.out.println("Please call this program as follows:" +
				"\n\tjava -jar igaedrewriter.jar " +
				"[-c:CONFIG_FILE_NAME] " +
				"[-sl:true|false] " +
				"-m:query|censor|both " +
				"-a:MPV|AMPV" +
				"\n\nwhere:" +
				"\n- CONFIG_FILE_NAME is the name (or full path) of the configuration file (default: \"./config.ini\")" +
				"\n- STORE_LOG can be \"true\" or \"false\" (default is true)" +
				"\n- m (mode) selects execution mode: query, censor, or both" +
				"\n- a (algorithm) selects the censor algorithm: MPV or AMPV (mandatory)" +
				"\n- dp (allowDataProperties) can be \"true\" or \"false\" (default is true)" +
				"\n- opt (optimize) can be \"true\" or \"false\" (default is false)"
		);
	}

	public static void printHelpMessageAndExit() {
		printHelpMessage();
		System.exit(1);
	}
}
