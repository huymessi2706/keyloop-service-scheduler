package com.keyloop.scheduler.service;

import java.time.DayOfWeek;
import java.util.List;
import java.util.Optional;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.keyloop.scheduler.exception.ResourceNotFoundException;
import com.keyloop.scheduler.model.Dealership;
import com.keyloop.scheduler.model.ServiceType;
import com.keyloop.scheduler.model.WorkingHours;
import com.keyloop.scheduler.repository.CatalogRepository;

/** The catalog module's public face. Other modules go through this class, never through its repository. */
@Service
@Transactional(readOnly = true)
public class CatalogService {

    private final CatalogRepository repository;

    CatalogService(CatalogRepository repository) {
        this.repository = repository;
    }

    public Dealership getDealership(long id) {
        return repository.findDealership(id).orElseThrow(() -> new ResourceNotFoundException("Dealership", id));
    }

    public ServiceType getServiceType(long id) {
        return repository.findServiceType(id).orElseThrow(() -> new ResourceNotFoundException("Service type", id));
    }

    /** Empty when the dealership is closed that weekday. */
    public Optional<WorkingHours> getWorkingHours(long dealershipId, DayOfWeek day) {
        return repository.findWorkingHours(dealershipId, day);
    }

    public List<Long> getActiveBayIds(long dealershipId, long bayTypeId) {
        return repository.findActiveBayIds(dealershipId, bayTypeId);
    }

    public List<Long> getQualifiedTechnicianIds(long dealershipId, long serviceTypeId) {
        return repository.findQualifiedTechnicianIds(dealershipId, serviceTypeId);
    }
}
