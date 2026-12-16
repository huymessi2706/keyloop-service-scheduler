package com.keyloop.scheduler.service;

import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.keyloop.scheduler.exception.ResourceNotFoundException;
import com.keyloop.scheduler.mapper.CatalogMapper;
import com.keyloop.scheduler.model.Dealership;
import com.keyloop.scheduler.model.ServiceType;
import com.keyloop.scheduler.repository.DealershipRepository;
import com.keyloop.scheduler.repository.ServiceBayRepository;
import com.keyloop.scheduler.repository.ServiceTypeRepository;
import com.keyloop.scheduler.repository.TechnicianRepository;

/**
 * Reference data (dealerships, service types, bays, technicians). Entities are loaded and mapped inside the
 * transaction; only immutable model records leave this class.
 */
@Service
@Transactional(readOnly = true)
public class CatalogService {

    private final DealershipRepository dealerships;
    private final ServiceTypeRepository serviceTypes;
    private final ServiceBayRepository bays;
    private final TechnicianRepository technicians;

    CatalogService(DealershipRepository dealerships, ServiceTypeRepository serviceTypes, ServiceBayRepository bays,
                   TechnicianRepository technicians) {
        this.dealerships = dealerships;
        this.serviceTypes = serviceTypes;
        this.bays = bays;
        this.technicians = technicians;
    }

    public Dealership getDealership(long id) {
        return dealerships.findWithSchedule(id).map(CatalogMapper::toModel)
                .orElseThrow(() -> new ResourceNotFoundException("Dealership", id));
    }

    public ServiceType getServiceType(long id) {
        return serviceTypes.findById(id).map(CatalogMapper::toModel)
                .orElseThrow(() -> new ResourceNotFoundException("Service type", id));
    }

    public List<Long> getActiveBayIds(long dealershipId, long bayTypeId) {
        return bays.findActiveIds(dealershipId, bayTypeId);
    }

    public List<Long> getQualifiedTechnicianIds(long dealershipId, long serviceTypeId) {
        return technicians.findQualifiedIds(dealershipId, serviceTypeId);
    }
}
