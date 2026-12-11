package org.postfly.sources;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

class SlugGeneratorTests {

    private final SlugGenerator generator = new SlugGenerator();

    @Test
    void generatesValidSlugsOf16Characters() {
        for (int i = 0; i < 100; i++) {
            String slug = generator.generate();

            assertThat(slug).hasSize(16);
            assertThat(SourceSlug.isValid(slug)).isTrue();
        }
    }

    @Test
    void usesNoVowelsAndNoDigitsThatReadLikeLetters() {
        for (int i = 0; i < 100; i++) {
            assertThat(generator.generate()).matches("[bcdfghjklmnpqrstvwxz2456789]+");
        }
    }

    @Test
    void doesNotRepeatItself() {
        Set<String> slugs = new HashSet<>();
        for (int i = 0; i < 10_000; i++) {
            slugs.add(generator.generate());
        }

        assertThat(slugs).hasSize(10_000);
    }

    @Test
    void usesTheWholeAlphabet() {
        Set<Character> seen = new HashSet<>();
        for (int i = 0; i < 1_000; i++) {
            for (char c : generator.generate().toCharArray()) {
                seen.add(c);
            }
        }

        assertThat(seen).hasSize(27);
    }
}
