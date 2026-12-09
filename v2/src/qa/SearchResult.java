package qa;

import java.util.ArrayList;
import java.util.List;

/**
 * 검색 결과를 담는 보조 클래스.
 */
public class SearchResult {
    Knowledge best;                   // 최고 점수 지식 (매칭 없으면 null)
    double score;                     // 최고 점수 (0.0 ~ 1.0)
    List<Knowledge> candidates;       // 후보 구간용 상위 3개
    List<Double> candidateScores;     // 각 후보의 점수

    public SearchResult(Knowledge best, double score,
                        List<Knowledge> candidates, List<Double> candidateScores) {
        this.best = best;
        this.score = score;
        this.candidates = candidates != null ? candidates : new ArrayList<>();
        this.candidateScores = candidateScores != null ? candidateScores : new ArrayList<>();
    }
}
