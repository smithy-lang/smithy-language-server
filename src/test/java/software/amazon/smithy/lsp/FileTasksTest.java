/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package software.amazon.smithy.lsp;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;

public class FileTasksTest {
    @Test
    public void laterRebuildOfSameFileSupersedesEarlierOne() {
        FileTasks tasks = new FileTasks();

        BooleanSupplier first = tasks.startRebuild("file:///a.smithy");
        assertThat(first.getAsBoolean(), is(false));

        BooleanSupplier second = tasks.startRebuild("file:///a.smithy");
        assertThat(first.getAsBoolean(), is(true));
        assertThat(second.getAsBoolean(), is(false));
    }

    @Test
    public void rebuildOfOtherFileDoesNotSupersede() {
        FileTasks tasks = new FileTasks();

        BooleanSupplier a = tasks.startRebuild("file:///a.smithy");
        tasks.startRebuild("file:///b.smithy");

        assertThat(a.getAsBoolean(), is(false));
    }

    @Test
    public void reloadIsDetectedByEarlierChecksButNotByLaterRebuilds() {
        FileTasks tasks = new FileTasks();
        BooleanSupplier before = tasks.reloadCheck("/project");
        tasks.startRebuild("file:///project/a.smithy");
        assertThat(before.getAsBoolean(), is(false));

        tasks.reload("/project");
        BooleanSupplier after = tasks.reloadCheck("/project");
        assertThat(before.getAsBoolean(), is(true));
        assertThat(after.getAsBoolean(), is(false));
    }
}
