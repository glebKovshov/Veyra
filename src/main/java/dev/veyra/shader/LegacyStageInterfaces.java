package dev.veyra.shader;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Adapts explicit GLSL stage interfaces for VulkanMod 0.6.7's name-linked parser. */
public final class LegacyStageInterfaces {
    private static final String QUALIFIERS = "(?:(?:flat|smooth|noperspective|centroid|sample)\\s+)*";
    private static final String LOCATION = "layout\\s*\\(\\s*location\\s*=\\s*(\\d+)\\s*\\)\\s*";
    private static final Pattern INTERFACE = Pattern.compile(
            "(?m)^[\\t ]*" + LOCATION + QUALIFIERS + "(in|out)\\s+" + QUALIFIERS
                    + "(\\w+)\\s+(\\w+)\\s*;");
    private static final Pattern IO_LOCATION = Pattern.compile(
            LOCATION + "(?=" + QUALIFIERS + "(?:in|out)\\b)");
    private static final Pattern FRAGMENT_OUTPUT = Pattern.compile(
            "(?m)^[\\t ]*(?:" + LOCATION + ")?out\\s+(\\w+)\\s+(\\w+)\\s*;[\\t ]*\\r?\\n?");
    private static final Pattern IDENTIFIER = Pattern.compile("\\b[A-Za-z_]\\w*\\b");

    private LegacyStageInterfaces() { }

    public record Sources(String vertex, String fragment) { }
    private record Variable(String type, String name) { }

    /**
     * Prepared sources have already been preprocessed and their comments masked. Match explicit
     * vertex outputs with fragment inputs before discarding locations for the legacy parser.
     * A shared, unused identifier preserves the link even when the GLSL names differ.
     */
    public static Sources link(String vertex, String fragment) {
        Map<Integer, Variable> outputs = declarations(vertex, "out");
        Map<Integer, Variable> inputs = declarations(fragment, "in");
        Map<String, String> vertexNames = new HashMap<>();
        Map<String, String> fragmentNames = new HashMap<>();
        Set<String> occupied = null;
        for (var entry : inputs.entrySet()) {
            int location = entry.getKey();
            Variable input = entry.getValue(), output = outputs.get(location);
            if (output == null) continue;
            if (!input.type().equals(output.type()))
                throw new IllegalArgumentException("Stage interface type mismatch at location " + location);
            if (input.name().equals(output.name())) continue;
            if (occupied == null) {
                occupied = new HashSet<>();
                Matcher identifiers = IDENTIFIER.matcher(vertex);
                while (identifiers.find()) occupied.add(identifiers.group());
                identifiers = IDENTIFIER.matcher(fragment);
                while (identifiers.find()) occupied.add(identifiers.group());
            }
            String name = "veyraLegacyLinked_" + location;
            while (!occupied.add(name)) name += "_";
            vertexNames.put(output.name(), name);
            fragmentNames.put(input.name(), name);
        }
        return new Sources(rename(vertex, vertexNames), rename(fragment, fragmentNames));
    }

    private static Map<Integer, Variable> declarations(String source, String direction) {
        Map<Integer, Variable> result = new HashMap<>();
        Matcher matcher = INTERFACE.matcher(source);
        while (matcher.find()) {
            if (!direction.equals(matcher.group(2))) continue;
            int location = Integer.parseInt(matcher.group(1));
            Variable previous = result.putIfAbsent(location, new Variable(matcher.group(3), matcher.group(4)));
            if (previous != null) throw new IllegalArgumentException("Duplicate " + direction + " location " + location);
        }
        return result;
    }

    private static String rename(String source, Map<String, String> names) {
        if (names.isEmpty()) return source;
        Matcher tokens = IDENTIFIER.matcher(source);
        StringBuilder result = new StringBuilder(source.length());
        while (tokens.find()) {
            String name = names.get(tokens.group());
            if (name != null) tokens.appendReplacement(result, Matcher.quoteReplacement(name));
        }
        tokens.appendTail(result);
        return result.toString();
    }

    public static String stripIoLocations(String source) {
        return IO_LOCATION.matcher(source).replaceAll("");
    }

    /** Hide fragment outputs before stripping interface locations; the parser accepts only one. */
    public static FragmentOutputs hideFragmentOutputs(String fragment) {
        Matcher matcher = FRAGMENT_OUTPUT.matcher(fragment);
        Set<Integer> locations = new HashSet<>();
        while (matcher.find()) {
            if (matcher.group(1) != null && !locations.add(Integer.parseInt(matcher.group(1))))
                throw new IllegalArgumentException("Duplicate fragment output location " + matcher.group(1));
        }
        matcher.reset();
        List<String> declarations = new ArrayList<>();
        StringBuilder hidden = new StringBuilder(fragment.length());
        int next = 0;
        while (matcher.find()) {
            int location;
            if (matcher.group(1) != null) location = Integer.parseInt(matcher.group(1));
            else {
                while (locations.contains(next)) next++;
                location = next++;
                locations.add(location);
            }
            declarations.add("layout(location = " + location + ") out " + matcher.group(2)
                    + " " + matcher.group(3) + ";\n");
            matcher.appendReplacement(hidden, "");
        }
        matcher.appendTail(hidden);
        return new FragmentOutputs(hidden.toString(), List.copyOf(declarations));
    }

    public record FragmentOutputs(String source, List<String> declarations) {
        public String restore(String parsed) {
            if (declarations.isEmpty()) return parsed;
            int insert = 0;
            for (String line : parsed.split("\\n", -1)) {
                String trimmed = line.trim();
                if (!(trimmed.startsWith("#version") || trimmed.startsWith("#extension") || trimmed.isEmpty())) break;
                insert += line.length() + 1;
            }
            insert = Math.min(insert, parsed.length());
            return parsed.substring(0, insert) + String.join("", declarations) + parsed.substring(insert);
        }
    }
}
