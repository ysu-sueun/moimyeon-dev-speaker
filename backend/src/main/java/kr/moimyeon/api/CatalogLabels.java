package kr.moimyeon.api;

import java.util.Map;

/**
 * 분야·시/도 코드의 화면 이름 (결정 011 D15). application.properties 는 ISO-8859-1 로 읽혀 한글이 깨지므로
 * 설정 파일에는 코드만 두고 한글은 여기 둔다. 설정에 있는 코드는 모두 여기 이름이 있어야 앱이 뜬다.
 */
final class CatalogLabels {
    private CatalogLabels() {}

    // 뒤의 4개는 speaker-app 분야(결정 021 J). 리더십·소통·디지털·인문은 기존 코드를 쓴다.
    static final Map<String, String> FIELDS = Map.ofEntries(
            Map.entry("HARASSMENT_PREVENTION", "성희롱 예방"),
            Map.entry("DISABILITY_AWARENESS", "장애인 인식개선"),
            Map.entry("PRIVACY", "개인정보 보호"),
            Map.entry("INDUSTRIAL_SAFETY", "산업안전"),
            Map.entry("WORKPLACE_BULLYING", "직장 내 괴롭힘 예방"),
            Map.entry("LEADERSHIP", "리더십"),
            Map.entry("COMMUNICATION_CS", "소통·CS"),
            Map.entry("DIGITAL_IT", "디지털·IT"),
            Map.entry("HUMANITIES", "인문·교양"),
            Map.entry("CAREER_EDUCATION", "진로·교육"),
            Map.entry("ECONOMY_FINANCE", "경제·금융"),
            Map.entry("HEALTH_PSYCHOLOGY", "건강·심리"),
            Map.entry("MARKETING_BRANDING", "마케팅·브랜딩"));

    static final Map<String, String> SIDO = Map.ofEntries(
            Map.entry("SEOUL", "서울특별시"), Map.entry("BUSAN", "부산광역시"), Map.entry("DAEGU", "대구광역시"),
            Map.entry("INCHEON", "인천광역시"), Map.entry("GWANGJU", "광주광역시"), Map.entry("DAEJEON", "대전광역시"),
            Map.entry("ULSAN", "울산광역시"), Map.entry("SEJONG", "세종특별자치시"), Map.entry("GYEONGGI", "경기도"),
            Map.entry("GANGWON", "강원특별자치도"), Map.entry("CHUNGBUK", "충청북도"), Map.entry("CHUNGNAM", "충청남도"),
            Map.entry("JEONBUK", "전북특별자치도"), Map.entry("JEONNAM", "전라남도"), Map.entry("GYEONGBUK", "경상북도"),
            Map.entry("GYEONGNAM", "경상남도"), Map.entry("JEJU", "제주특별자치도"));
}
