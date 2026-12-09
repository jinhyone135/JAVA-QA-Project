package prototype;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * [초기 v1 프로토타입] 질문-답변 한 건 데이터 모델.
 */
public class Knowledge implements Serializable, Comparable<Knowledge> {
    private static final long serialVersionUID = 1L;

    String question;
    List<String> aliases;
    String answer;
    int hitCount;

    transient Set<String> gramCache;

    public Knowledge(String question, String answer) {
        this.question = question;
        this.answer = answer;
        this.aliases = new ArrayList<>();
        this.hitCount = 0;
        this.gramCache = null;
    }

    @Override
    public int compareTo(Knowledge other) {
        int cmp = Integer.compare(this.hitCount, other.hitCount);
        if (cmp != 0) return cmp;
        String q1 = this.question == null ? "" : this.question;
        String q2 = other.question == null ? "" : other.question;
        return q2.compareTo(q1);
    }
}
