package kr.moimyeon.api;

import java.util.LinkedHashSet;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 강의 분야·시/도 고정 목록 (결정 011 D15). 고를 수 있는 코드와 순서는 moimyeon.catalog.*, 한글 이름은 {@link CatalogLabels}.
 * DB 에는 코드만 저장한다(분야 field_code, 시/도 sido).
 */
@ConfigurationProperties("moimyeon.catalog")
record InstructorCatalog(List<String> fields, List<String> sido, int maxRegions) {
    record Item(String code, String label) {}

    InstructorCatalog {
        fields = checked(fields, CatalogLabels.FIELDS.keySet(), "fields");
        sido = checked(sido, CatalogLabels.SIDO.keySet(), "sido");
        if (maxRegions < 1) throw new IllegalArgumentException("moimyeon.catalog.max-regions must be at least 1");
    }

    private static List<String> checked(List<String> codes, java.util.Set<String> labelled, String name) {
        if (codes == null || codes.isEmpty()) throw new IllegalArgumentException("moimyeon.catalog." + name + " must not be empty");
        for (String code : codes) if (!labelled.contains(code))
            throw new IllegalArgumentException("moimyeon.catalog." + name + ": no label for code " + code);
        if (new LinkedHashSet<>(codes).size() != codes.size()) throw new IllegalArgumentException("moimyeon.catalog." + name + " has duplicates");
        return List.copyOf(codes);
    }

    boolean knownField(String code) { return code != null && fields.contains(code); }
    boolean knownSido(String code) { return code != null && sido.contains(code); }
    String fieldLabel(String code) { return CatalogLabels.FIELDS.getOrDefault(code, code); }
    String sidoLabel(String code) { return CatalogLabels.SIDO.getOrDefault(code, code); }
    List<Item> fieldItems() { return fields.stream().map(c -> new Item(c, fieldLabel(c))).toList(); }
    List<Item> sidoItems() { return sido.stream().map(c -> new Item(c, sidoLabel(c))).toList(); }
}
