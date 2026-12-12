import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** Checks source-level layout contracts. It does not render Compose or measure pixels. */
class UiLayoutCheck {
    private static final String APP_PACKAGE = "com.moriafly.universeplayer";
    private static final Path APP = Path.of("app/src/main/kotlin/com/moriafly/universeplayer");
    private static final String LIST_PAGE = "GlasmioPinnedListPage";
    private static final Pattern SCREEN = Pattern.compile("(?m)^(?:(?:internal|public|private) )?fun (\\w+Screen)\\s*\\(");
    private static final Pattern NON_CODE = Pattern.compile(
        "\"\"\"[\\s\\S]*?\"\"\"|\"(?:\\\\.|[^\"\\\\\\r\\n])*\"|'(?:\\\\.|[^'\\\\\\r\\n])+'|//[^\\r\\n]*|/\\*[\\s\\S]*?\\*/"
    );
    private static final Map<String, String> SCREEN_CONTAINERS = Map.of(
        "PlayerScreen", "SharedTransitionLayout",
        "QueueManagerScreen", "ChoiceDialog",
        "QueuePickerScreen", "GlasmioBottomSheet",
        "LyricsEditorScreen", "GlasmioBottomSheet",
        "SmartPlaylistEditorScreen", "GlasmioBottomSheet",
        "TrackTagEditorScreen", "GlasmioBottomSheet"
    );
    private static final List<String> LIST_CONTAINERS = List.of("ScreenList", "CollectionLinksPage", "SongCollectionPage");
    private static final Pattern LAYOUT = Pattern.compile("\\b(?:Box|BoxWithConstraints|Column|Row)\\s*\\(");
    private static final Pattern INSET_MODIFIER = Pattern.compile(
        "\\.(?:statusBarsPadding|safeDrawingPadding|windowInsetsPadding|systemBarsPadding)\\s*\\("
    );

    private final List<String> problems = new ArrayList<>();
    private final Map<Path, Source> sources = new HashMap<>();
    private final Map<String, String> screenPackages = new HashMap<>();
    private int screenCount;

    public static void main(String[] args) throws IOException {
        var check = new UiLayoutCheck();
        check.run();
        if (!check.problems.isEmpty()) {
            check.problems.forEach(System.err::println);
            System.exit(1);
        }
        System.out.printf("UI layout check passed (%d screens)%n", check.screenCount);
    }

    private void run() throws IOException {
        try (var files = Files.walk(APP)) {
            for (Path path : files.filter(file -> file.toString().endsWith(".kt")).sorted().toList()) {
                String code = NON_CODE.matcher(Files.readString(path))
                    .replaceAll(match -> match.group().replaceAll("[^\\r\\n]", " "));
                Source source = new Source(path, code);
                sources.put(APP.relativize(path), source);
                checkScreens(source);
            }
        }
        if (screenCount == 0) throw new IllegalStateException("No screens found. Run from the repository root.");

        Source shared = source("ui/component/ScreenList.kt");
        if (!Pattern.compile("\\bshowsLargeTitle\\s*:\\s*Boolean\\s*=\\s*true\\b").matcher(shared.code()).find()) {
            report(shared, 0, "ScreenList must show the large title by default.");
        }
        Call page = require(shared, shared.code(), LIST_PAGE);
        if (page != null) {
            requireArgument(shared, page, "horizontalContentPadding", "0.dp");
            requireArgument(shared, page, "largeTitleHorizontalPadding", "IosPageHorizontalPadding");
            requireArgument(shared, page, "listState", "listState");
            requireArgument(shared, page, "showsLargeTitle", "showsLargeTitle");
            String modifier = page.argument("modifier");
            if (modifier != null && (INSET_MODIFIER.matcher(modifier).find() || hasTopOrSidePadding(modifier))) {
                report(shared, page.start(), "Leave top and side insets to the Glasmio page.");
            }
        }
        checkOuterInsets(shared, shared.code(), LIST_PAGE);
        Source collections = source("ui/component/library/CollectionPages.kt");
        for (String name : LIST_CONTAINERS.subList(1, LIST_CONTAINERS.size())) {
            String body = functionBody(collections.code(), name);
            if (call(body, "ScreenList") == null) {
                report(collections, 0, name + " must use ScreenList to keep the same insets and scroll-edge blur.");
            }
            checkOuterInsets(collections, body, "ScreenList");
        }

        Source host = source("ui/main/UniversePlayerApp.kt");
        Call scaffold = require(host, host.code(), "GlasmioScaffold");
        if (scaffold != null) {
            requireArgument(host, scaffold, "edgeBlur", "true");
            checkOuterInsets(host, trailingBlock(host.code(), scaffold.end()), "LibraryNavigation", "SearchScreen", "SettingsScreen");
        }
        Source activity = source("MainActivity.kt");
        require(activity, activity.code(), "enableEdgeToEdge");
        checkRecentArtwork();
        checkPlaybackControls();
    }

    private void checkScreens(Source source) {
        var entry = SCREEN.matcher(source.code());
        while (entry.find()) {
            screenCount++;
            String name = entry.group(1);
            Path relative = APP.relativize(source.path());
            if (relative.getNameCount() != 4 || !relative.startsWith(Path.of("ui", "screen"))
                || !relative.getFileName().toString().equals(name + ".kt")) {
                report(source, entry.start(), "Place " + name + " in ui/screen/<feature>/" + name + ".kt.");
            } else {
                String expected = APP_PACKAGE + ".ui.screen." + relative.getName(2);
                var declaration = Pattern.compile("(?m)^package\\s+(\\S+)").matcher(source.code());
                if (!declaration.find() || !declaration.group(1).equals(expected)) {
                    report(source, entry.start(), "Package must be " + expected + ".");
                }
                String existing = screenPackages.putIfAbsent(expected, name);
                if (existing != null) report(source, entry.start(), "Use a separate screen package from " + existing + ".");
            }

            String body = blockAfter(source.code(), closing(source.code(), entry.end() - 1) + 1);
            String container = SCREEN_CONTAINERS.get(name);
            if (container != null) {
                if (call(body, container) == null) {
                    report(source, entry.start(), "Use " + container + " for this screen's layout.");
                }
            } else {
                checkListScreen(source, body, entry.start());
            }
        }
    }

    private void checkListScreen(Source source, String body, int offset) {
        if (LIST_CONTAINERS.stream().noneMatch(api -> call(body, api) != null)) {
            report(source, offset, "Use ScreenList or the shared collection pages for title collapse and progressive blur.");
        }
        Call list = call(body, "ScreenList");
        if (list != null && "false".equals(list.argument("showsLargeTitle"))) {
            report(source, offset, "Keep the large title at the scroll start. Artwork pages may switch based on visible artwork.");
        }
        if (call(body, "LazyColumn") != null || call(body, "LazyVerticalGrid") != null || call(body, LIST_PAGE) != null) {
            report(source, offset, "Use the shared list content instead of adding another vertically scrolling page or pinned layout.");
        }
        checkOuterInsets(source, body, LIST_CONTAINERS.toArray(String[]::new));
    }

    private void checkOuterInsets(Source source, String body, String... pages) {
        int contentStart = source.code().indexOf(body);
        var layout = LAYOUT.matcher(body);
        while (layout.find()) {
            int end = closing(body, layout.end() - 1);
            String args = body.substring(layout.end(), end);
            if (!INSET_MODIFIER.matcher(args).find() && !hasTopOrSidePadding(args)) continue;
            String child = trailingBlock(body, end + 1);
            for (String page : pages) {
                if (call(child, page) != null) {
                    report(source, contentStart + layout.start(), "Remove the extra top or side padding around " + page + ". Its container owns those insets.");
                    break;
                }
            }
        }
    }

    private static boolean hasTopOrSidePadding(String code) {
        var padding = Pattern.compile("\\.padding\\s*\\(").matcher(code);
        while (padding.find()) {
            int end = closing(code, padding.end() - 1);
            var call = new Call(padding.start(), end + 1, code.substring(padding.end(), end));
            if (call.arguments().isBlank()) continue;
            if (call.arguments().indexOf('=') < 0) return true;
            for (String side : List.of("horizontal", "vertical", "top", "start", "end")) {
                String value = call.argument(side);
                if (value != null && !value.equals("0.dp")) return true;
            }
        }
        return false;
    }

    private void checkRecentArtwork() {
        Source home = source("ui/screen/library/LibraryScreen.kt");
        int card = home.code().indexOf("fun RecentSongCard(");
        if (card >= 0) {
            Call column = require(home, home.code().substring(card), "Column");
            if (column != null && call(column.arguments(), "clip") != null) {
                report(home, card, "Clip the artwork in Cover. The outside of the card includes the text.");
            }
        }
    }

    private void checkPlaybackControls() {
        Source actions = source("ui/component/library/LibraryPlaybackActions.kt");
        Call appearance = require(actions, actions.code(), "copy");
        if (appearance != null) requireArgument(actions, appearance, "reduceTransparency", "true");

        Source rows = source("ui/component/library/LibraryRows.kt");
        Call options = require(rows, rows.code(), "OptionsMenu");
        if (options != null) requireArgument(rows, options, "plainAnchor", "true");

        Source player = source("ui/screen/player/PlaybackControls.kt");
        int transport = player.code().indexOf("fun Transport(");
        if (transport < 0) {
            report(player, 0, "Expected the transport control group.");
        } else {
            int params = player.code().indexOf('(', transport);
            String body = blockAfter(player.code(), closing(player.code(), params) + 1);
            if (Pattern.compile("\\bplayback\\.failure\\b").matcher(body).find()) {
                report(player, transport, "Keep playback errors in the app notice layer, outside transport measurement.");
            }
        }
    }

    private Source source(String relative) {
        Source value = sources.get(Path.of(relative));
        if (value == null) throw new IllegalStateException("Missing UI contract source: " + relative);
        return value;
    }

    private Call require(Source source, String code, String name) {
        Call found = call(code, name);
        if (found == null) report(source, 0, "Expected a " + name + " call.");
        return found;
    }

    private void requireArgument(Source source, Call call, String parameter, String expected) {
        if (!expected.equals(call.argument(parameter))) {
            report(source, call.start(), "Expected " + parameter + " = " + expected + ".");
        }
    }

    private void report(Source source, int offset, String message) {
        long line = 1 + source.code().substring(0, offset).chars().filter(ch -> ch == '\n').count();
        problems.add(source.path() + ":" + line + ": " + message);
    }

    private static Call call(String code, String name) {
        var matcher = Pattern.compile("\\b" + name + "\\s*\\(").matcher(code);
        if (!matcher.find()) return null;
        int end = closing(code, matcher.end() - 1);
        return new Call(matcher.start(), end + 1, code.substring(matcher.end(), end));
    }

    private static String blockAfter(String code, int offset) {
        int start = code.indexOf('{', offset);
        return start < 0 ? "" : code.substring(start + 1, closing(code, start));
    }

    private static String trailingBlock(String code, int offset) {
        while (offset < code.length() && Character.isWhitespace(code.charAt(offset))) offset++;
        return offset < code.length() && code.charAt(offset) == '{' ? blockAfter(code, offset) : "";
    }

    private static String functionBody(String code, String name) {
        Call parameters = call(code, name);
        return parameters == null ? "" : blockAfter(code, parameters.end());
    }

    private static int closing(String code, int start) {
        char open = code.charAt(start);
        char close = switch (open) { case '(' -> ')'; case '[' -> ']'; case '{' -> '}'; default -> throw new IllegalArgumentException(); };
        int depth = 1;
        for (int index = start + 1; index < code.length(); index++) {
            char token = code.charAt(index);
            if (token == open) depth++;
            if (token == close && --depth == 0) return index;
        }
        throw new IllegalArgumentException("Unclosed layout expression");
    }

    private record Source(Path path, String code) {}

    private record Call(int start, int end, String arguments) {
        String argument(String name) {
            int start = 0;
            for (int index = 0; index <= arguments.length(); index++) {
                char token = index == arguments.length() ? ',' : arguments.charAt(index);
                if (token == '(' || token == '[' || token == '{') {
                    index = closing(arguments, index);
                } else if (token == ',') {
                    String argument = arguments.substring(start, index).strip();
                    int equals = argument.indexOf('=');
                    if (equals >= 0 && argument.substring(0, equals).strip().equals(name)) {
                        return argument.substring(equals + 1).replaceAll("\\s+", "");
                    }
                    start = index + 1;
                }
            }
            return null;
        }
    }
}
