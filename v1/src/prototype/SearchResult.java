package prototype;

import java.util.ArrayList;
import java.util.List;

/**
 * [초기 v1 프로토타입] 검색 결과 보조 클래스.
 */
public class SearchResult {
    Knowledge best;
    double score;
    List<Knowledge> candidates;
    List<Double> candidateScores;

    public SearchResult(Knowledge best, double score,
                        List<Knowledge> candidates, List<Double> candidateScores) {
        this.best = best;
        this.score = score;
        this.candidates = candidates != null ? candidates : new ArrayList<>();
        this.candidateScores = candidateScores != null ? candidateScores : new ArrayList<>();
    }
}
