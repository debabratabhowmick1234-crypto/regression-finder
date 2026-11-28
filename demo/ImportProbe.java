public class ImportProbe {
    public static void main(String[] args) {
        String csv = "city,country\nKolkata,India\nTokyo,Japan";
        int actual = CsvParser.countRows(csv);
        System.out.println("Expected 3 rows, imported " + actual + " rows.");
        if (actual != 3) System.exit(10);
    }
}
