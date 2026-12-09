package qa;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 질문-답변 한 건을 표현하는 데이터 모델.
 * 직렬화(Serializable) 및 자주 묻는 질문 정렬(Comparable)을 지원한다.
 */
public class Knowledge implements Serializable, Comparable<Knowledge> {
    private static final long serialVersionUID = 1L;

    String question;                  // 대표 질문
    List<String> aliases;             // 동의어 / 별칭 (쓸수록 쌓임)
    String answer;                    // 답변
    int hitCount;                     // 조회 횟수

    transient Set<String> gramCache;  // 재계산 캐시 (직렬화 제외)

    public Knowledge(String question, String answer) {
        this.question = question;
        this.answer = answer;
        this.aliases = new ArrayList<>();
        this.hitCount = 0;
        this.gramCache = null;
    }

    /**
     * hitCount 오름차순 기본 정렬.
     * PriorityQueue(Comparator.reverseOrder()) 와 함께 쓰면 hitCount가 큰 항목이 먼저 나온다.
     */
    @Override
    public int compareTo(Knowledge other) {
        int cmp = Integer.compare(this.hitCount, other.hitCount);
        if (cmp != 0) {
            return cmp;
        }
        String q1 = this.question == null ? "" : this.question;
        String q2 = other.question == null ? "" : other.question;
        return q2.compareTo(q1);
    }

    @Override
    public String toString() {
        return question + " (조회 " + hitCount + "회, 별칭 " + (aliases == null ? 0 : aliases.size()) + "개)";
    }
}
