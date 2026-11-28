public final class CsvParser {
    private CsvParser() {}

    public static int countRows(String csv) {
        if (csv.isEmpty()) return 0;
        String[] lines = csv.split("\n", -1);
        return lines.length - (lines[lines.length - 1].isEmpty() ? 1 : 0);
    }
}
