/*
 *    Copyright [2007-2025] [wisemapping]
 *
 *   Licensed under WiseMapping Public License, Version 1.0 (the "License").
 *   It is basically the Apache License, Version 2.0 (the "License") plus the
 *   "powered by wisemapping" text requirement on every single page;
 *   you may not use this file except in compliance with the License.
 *   You may obtain a copy of the license at
 *
 *       https://github.com/wisemapping/wisemapping-open-source/blob/main/LICENSE.md
 *
 *   Unless required by applicable law or agreed to in writing, software
 *   distributed under the License is distributed on an "AS IS" BASIS,
 *   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *   See the License for the specific language governing permissions and
 *   limitations under the License.
 */

package com.wisemapping.dao;

import com.wisemapping.model.BatchJobRun;
import com.wisemapping.model.BatchJobRun.Status;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.TypedQuery;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Calendar;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** The runs of the scheduled jobs. Each write is its own transaction: what a job does never undoes its record. */
@Repository
public class BatchJobRunManager {
    private static final List<Status> UNFINISHED = List.of(Status.QUEUED, Status.RUNNING);

    @PersistenceContext
    private EntityManager entityManager;

    @NotNull
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public BatchJobRun save(@NotNull BatchJobRun run) {
        return entityManager.merge(run);
    }

    /** The runs, the last one first. */
    @NotNull
    @Transactional(readOnly = true)
    public List<BatchJobRun> find(@Nullable String jobId, int offset, int limit) {
        return query("SELECT r", jobId, " ORDER BY r.id DESC", BatchJobRun.class)
                .setFirstResult(offset)
                .setMaxResults(limit)
                .getResultList();
    }

    @Transactional(readOnly = true)
    public long count(@Nullable String jobId) {
        return query("SELECT COUNT(r)", jobId, "", Long.class).getSingleResult();
    }

    @NotNull
    private <T> TypedQuery<T> query(@NotNull String select, @Nullable String jobId, @NotNull String order,
            @NotNull Class<T> type) {
        final String all = select + " FROM com.wisemapping.model.BatchJobRun r";
        return jobId == null
                ? entityManager.createQuery(all + order, type)
                : entityManager.createQuery(all + " WHERE r.jobId = :jobId" + order, type).setParameter("jobId", jobId);
    }

    @NotNull
    public Optional<BatchJobRun> findLast(@NotNull String jobId) {
        return find(jobId, 0, 1).stream().findFirst();
    }

    /** Closes the runs that a stop of the server cut: nothing else would. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public int interruptUnfinished(@NotNull Calendar requestedBefore) {
        return entityManager.createQuery("UPDATE com.wisemapping.model.BatchJobRun r SET r.status = :interrupted "
                        + "WHERE r.status IN :unfinished AND r.requestedAt < :before")
                .setParameter("interrupted", Status.INTERRUPTED)
                .setParameter("unfinished", UNFINISHED)
                .setParameter("before", requestedBefore)
                .executeUpdate();
    }

    /** The same, except the given runs: those this server has. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public int interruptUnfinished(@NotNull Calendar requestedBefore, @NotNull Set<Integer> except) {
        if (except.isEmpty()) {
            return interruptUnfinished(requestedBefore);
        }
        return entityManager.createQuery("UPDATE com.wisemapping.model.BatchJobRun r SET r.status = :interrupted "
                        + "WHERE r.status IN :unfinished AND r.requestedAt < :before AND r.id NOT IN :except")
                .setParameter("interrupted", Status.INTERRUPTED)
                .setParameter("unfinished", UNFINISHED)
                .setParameter("before", requestedBefore)
                .setParameter("except", except)
                .executeUpdate();
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public int deleteBefore(@NotNull Calendar date) {
        return entityManager.createQuery("DELETE FROM com.wisemapping.model.BatchJobRun r WHERE r.requestedAt < :date")
                .setParameter("date", date)
                .executeUpdate();
    }
}
