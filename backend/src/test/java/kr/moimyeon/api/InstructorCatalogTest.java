package kr.moimyeon.api;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import static org.assertj.core.api.Assertions.assertThat;

/** 실제 application.properties 의 분야·시/도 코드가 묶이고, 모든 코드에 한글 이름이 있는지(결정 011 D15). */
class InstructorCatalogTest {
    @Configuration @EnableConfigurationProperties(InstructorCatalog.class)
    static class Config {}

    final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer()).withUserConfiguration(Config.class);

    @Test void readsApprovedListsWithKoreanLabels() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            var catalog = context.getBean(InstructorCatalog.class);
            assertThat(catalog.fieldItems()).extracting(InstructorCatalog.Item::label).containsExactly("성희롱 예방", "장애인 인식개선",
                    "개인정보 보호", "산업안전", "직장 내 괴롭힘 예방", "리더십", "소통·CS", "디지털·IT", "인문·교양",
                    // 결정 021 J: speaker-app 분야 4개를 뒤에 더함
                    "진로·교육", "경제·금융", "건강·심리", "마케팅·브랜딩");
            assertThat(catalog.sidoItems()).hasSize(17).extracting(InstructorCatalog.Item::label)
                    .contains("서울특별시", "세종특별자치시", "강원특별자치도", "전북특별자치도", "제주특별자치도");
            assertThat(catalog.maxRegions()).isEqualTo(30);
            assertThat(catalog.knownField("PRIVACY")).isTrue();
            assertThat(catalog.knownField("privacy")).isFalse();
        });
    }

    @Test void badCodeOrEmptyListStopsTheContext() {
        runner.withPropertyValues("moimyeon.catalog.fields=PRIVACY,UNKNOWN_FIELD").run(c -> assertThat(c).as("이름 없는 코드").hasFailed());
        runner.withPropertyValues("moimyeon.catalog.sido=SEOUL,SEOUL").run(c -> assertThat(c).as("중복").hasFailed());
        new ApplicationContextRunner().withUserConfiguration(Config.class).run(c -> assertThat(c).hasFailed());
    }
}
