/*
 * Copyright (c) 2021 PANTHEON.tech, s.r.o. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.gnmi.southbound.provider;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.eclipse.jdt.annotation.NonNull;
import org.eclipse.jdt.annotation.Nullable;
import org.opendaylight.aaa.encrypt.AAAEncryptionService;
import org.opendaylight.gnmi.connector.gnmi.session.impl.GnmiSessionFactory;
import org.opendaylight.gnmi.connector.gnmi.session.impl.GnmiSessionFactoryImpl;
import org.opendaylight.gnmi.connector.session.SessionManagerFactoryImpl;
import org.opendaylight.gnmi.southbound.device.connection.DeviceConnectionInitializer;
import org.opendaylight.gnmi.southbound.device.connection.DeviceConnectionManager;
import org.opendaylight.gnmi.southbound.device.session.security.GnmiSecurityProvider;
import org.opendaylight.gnmi.southbound.device.session.security.KeystoreGnmiSecurityProvider;
import org.opendaylight.gnmi.southbound.identifier.IdentifierUtils;
import org.opendaylight.gnmi.southbound.listener.GnmiNodeListener;
import org.opendaylight.gnmi.southbound.mountpoint.GnmiMountPointRegistrator;
import org.opendaylight.gnmi.southbound.mountpoint.broker.GnmiDataBrokerFactoryImpl;
import org.opendaylight.gnmi.southbound.schema.SchemaContextHolder;
import org.opendaylight.gnmi.southbound.schema.certstore.impl.CertificationStorageServiceImpl;
import org.opendaylight.gnmi.southbound.schema.certstore.rpc.CertificationStorageServiceRpcImpl;
import org.opendaylight.gnmi.southbound.schema.impl.SchemaContextHolderImpl;
import org.opendaylight.gnmi.southbound.schema.loader.api.YangLoadException;
import org.opendaylight.gnmi.southbound.schema.loader.api.YangLoaderService;
import org.opendaylight.gnmi.southbound.schema.yangstore.impl.YangDataStoreServiceImpl;
import org.opendaylight.gnmi.southbound.schema.yangstore.impl.YangModelsChangeListener;
import org.opendaylight.gnmi.southbound.schema.yangstore.rpc.YangStorageServiceRpcImpl;
import org.opendaylight.gnmi.southbound.schema.yangstore.service.YangDataStoreService;
import org.opendaylight.gnmi.southbound.timeout.TimeoutUtils;
import org.opendaylight.mdsal.binding.api.DataBroker;
import org.opendaylight.mdsal.binding.api.RpcProviderService;
import org.opendaylight.mdsal.binding.api.WriteTransaction;
import org.opendaylight.mdsal.common.api.LogicalDatastoreType;
import org.opendaylight.mdsal.dom.api.DOMMountPointService;
import org.opendaylight.yang.gen.v1.urn.opendaylight.gnmi.topology.rev210316.GnmiTopologyTypesBuilder;
import org.opendaylight.yang.gen.v1.urn.tbd.params.xml.ns.yang.network.topology.rev131021.TopologyId;
import org.opendaylight.yang.gen.v1.urn.tbd.params.xml.ns.yang.network.topology.rev131021.network.topology.Topology;
import org.opendaylight.yang.gen.v1.urn.tbd.params.xml.ns.yang.network.topology.rev131021.network.topology.TopologyBuilder;
import org.opendaylight.yang.gen.v1.urn.tbd.params.xml.ns.yang.network.topology.rev131021.network.topology.topology.TopologyTypesBuilder;
import org.opendaylight.yangtools.yang.model.spi.source.YangTextToIRSourceTransformer;
import org.opendaylight.yangtools.yang.parser.api.YangParserFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Provides gNMI southbound.
 */
public class GnmiSouthboundProvider implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(GnmiSouthboundProvider.class);

    private final List<AutoCloseable> closeables;
    private final DOMMountPointService mountPointService;
    private final DataBroker dataBroker;
    private final RpcProviderService rpcProvider;
    private final ExecutorService gnmiExecutorService;
    private final AAAEncryptionService encryptionService;
    private final YangTextToIRSourceTransformer textToIrTransformer;
    /**
     * Optional list of YangLoaderService which loads initial yang models to datastore.
     * These models are then used to construct schema context for gNMI devices based on gNMI.CapabilityResponse.
     */
    private final List<YangLoaderService> initialYangsLoaders;
    /**
     * Optional custom yang parser used for parsing provided yang models.
     */
    private final YangParserFactory parserFactory;

    public GnmiSouthboundProvider(final DOMMountPointService mountService, final DataBroker dataBroker,
            final RpcProviderService rpcProvider, final ExecutorService gnmiExecutorService,
            final List<YangLoaderService> initialYangsLoaders, final AAAEncryptionService encryptionService,
            final @Nullable YangParserFactory parserFactory, final YangTextToIRSourceTransformer textToIrTransformer) {
        this.mountPointService = mountService;
        this.dataBroker = dataBroker;
        this.gnmiExecutorService = gnmiExecutorService;
        this.closeables = new ArrayList<>();
        this.rpcProvider = rpcProvider;
        this.initialYangsLoaders = initialYangsLoaders;
        this.encryptionService = encryptionService;
        this.parserFactory = parserFactory;
        this.textToIrTransformer = textToIrTransformer;
    }

    public void init() throws ExecutionException, InterruptedException, TimeoutException, YangLoadException {
        LOG.info("gNMI init started");
        //----Load initial yang models to datastore and register yang load rpc----
        final YangDataStoreService yangDataStoreService = new YangDataStoreServiceImpl(dataBroker);
        final YangStorageServiceRpcImpl yangStorageServiceRpc = new YangStorageServiceRpcImpl(yangDataStoreService);
        closeables.add(rpcProvider.registerRpcImplementations(yangStorageServiceRpc.getRpcClassToInstanceMap()));

        final CertificationStorageServiceImpl certStorageService
                = new CertificationStorageServiceImpl(encryptionService, dataBroker);
        final CertificationStorageServiceRpcImpl certStorageServiceRpc
                = new CertificationStorageServiceRpcImpl(certStorageService);
        closeables.add(rpcProvider
                .registerRpcImplementations(certStorageServiceRpc.getRpcClassToInstanceMap()));

        // Load initial Yang models
        if (!initialYangsLoaders.isEmpty()) {
            LOG.info("Loading provided initial yang loaders");
            for (YangLoaderService loaderService : initialYangsLoaders) {
                loaderService.load(yangDataStoreService);
            }
        }

        //----Start and wire up core components----
        final SchemaContextHolder schemaContextHolder =
                new SchemaContextHolderImpl(yangDataStoreService, parserFactory, textToIrTransformer);
        // Schema contexts built from the stored models are discarded when the stored models change
        closeables.add(dataBroker.registerTreeChangeListener(LogicalDatastoreType.OPERATIONAL,
            IdentifierUtils.GNMI_YANG_MODELS_PATH, new YangModelsChangeListener(schemaContextHolder)));
        final GnmiMountPointRegistrator mountPointRegistrator = new GnmiMountPointRegistrator(mountPointService);
        closeables.add(mountPointRegistrator);

        final GnmiSecurityProvider securityProvider = new KeystoreGnmiSecurityProvider(certStorageService);
        final GnmiSessionFactory gnmiSessionFactory = new GnmiSessionFactoryImpl();
        final DeviceConnectionInitializer deviceConnectionInitializer = new DeviceConnectionInitializer(
                securityProvider, new SessionManagerFactoryImpl(gnmiSessionFactory), dataBroker, gnmiExecutorService);
        closeables.add(deviceConnectionInitializer);

        final DeviceConnectionManager deviceConnectionManager = new DeviceConnectionManager(
                mountPointRegistrator, schemaContextHolder, new GnmiDataBrokerFactoryImpl(),
                deviceConnectionInitializer, dataBroker, gnmiExecutorService);
        closeables.add(deviceConnectionManager);

        final GnmiNodeListener topologyNodeListener = new GnmiNodeListener(
                deviceConnectionManager, dataBroker, gnmiExecutorService);

        //-----Init gNMI topology------
        initGnmiTopology();
        closeables.add(dataBroker.registerTreeChangeListener(LogicalDatastoreType.CONFIGURATION,
            IdentifierUtils.GNMI_NODE_DTI, topologyNodeListener));
        LOG.info("gNMI south-bound has successfully started");
    }

    private void initGnmiTopology() throws ExecutionException, InterruptedException, TimeoutException {
        Topology topology = new TopologyBuilder().setTopologyId(new TopologyId(IdentifierUtils.GNMI_TOPOLOGY_ID))
                .setTopologyTypes(new TopologyTypesBuilder()
                        .addAugmentation(new GnmiTopologyTypesBuilder()
                                .build())
                        .build())
                .build();
        @NonNull WriteTransaction configTx = dataBroker.newWriteOnlyTransaction();
        configTx.merge(LogicalDatastoreType.CONFIGURATION, IdentifierUtils.GNMI_TOPOLOGY_PATH, topology);
        configTx.commit().get(TimeoutUtils.DATASTORE_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);

        @NonNull WriteTransaction operTx = dataBroker.newWriteOnlyTransaction();
        operTx.merge(LogicalDatastoreType.OPERATIONAL, IdentifierUtils.GNMI_TOPOLOGY_PATH, topology);
        operTx.commit().get(TimeoutUtils.DATASTORE_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
    }

    @Override
    public void close() throws Exception {
        for (AutoCloseable closable : closeables) {
            closable.close();
        }
    }
}
